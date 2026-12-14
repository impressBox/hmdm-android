/*
 * Copyright (C) 2026 impressBox
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hmdm.launcher.impressbox.events;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

/**
 * Takes documents from the on-device EventQueue and posts them to the log server (docs/launcher-events.md,
 * "Transport"). Pure Java: Android supplies the transport, the switch and the network state.
 *
 * Everything runs on one background thread of its own, so a caller on the UI thread only hands over a line
 * ({@link #log}) and never waits for a file or the network.
 *
 * - A flush sends the oldest documents (at most {@link EventQueue#MAX_BATCH_DOCUMENTS}, {@link
 *   EventQueue#MAX_BATCH_BYTES} before gzip) as gzip NDJSON. Any 2xx answer removes them from the queue.
 * - 4xx (except 408 and 429): the server will not accept this batch, a retry would fail the same way. The batch is
 *   dropped and counted; the next successful flush is followed by one warn line that says how many were refused.
 * - 5xx, 408, 429, other codes, timeouts and I/O errors: the batch stays; wait 30 s, then double up to 300 s, plus
 *   up to 10 % of random delay, so a fleet that lost the server does not come back in step.
 * - Normal cadence 60 s plus up to 5 s of random delay; a full batch waiting is followed by the next one after 1 s;
 *   50 documents waiting start a flush at once (unless the last attempt failed).
 * - Offline: nothing is sent. Metered network: at most one batch per 15 minutes.
 * - Queue overflow is reported ahead of the next batch as launcher.events.dropped (EventQueue.takeDropped). The
 *   report is not put into the queue (a full queue would cut one more document for it): it rides in front of the
 *   next POST, and in front of every retry, until a POST is answered.
 */
public final class ElkUploader {

    public enum Network {
        OFFLINE, METERED, UNMETERED
    }

    public enum Outcome {
        /** Nothing waits in the queue. */
        IDLE,
        /** A batch was delivered. */
        SENT,
        /** The server refused the batch for good (4xx): dropped and counted. */
        REJECTED,
        /** The batch stays in the queue and is sent later (5xx, timeout, I/O error, 408, 429). */
        RETRY,
        /** Not tried: switched off or no network or metered and too soon. */
        SKIPPED
    }

    /** Posts one gzip body, returns the HTTP status. Throws for I/O errors and timeouts. */
    public interface Transport {
        int post(byte[] gzipBody) throws IOException;
    }

    public interface Conditions {
        /** elk_enabled. Checked at every line and every flush. */
        boolean enabled();

        Network network();
    }

    /** The document builder to use now (its device number can change after the first sync). */
    public interface Documents {
        EventDocuments current();
    }

    public static final class Timing {
        public long intervalMs = 60_000;
        public long jitterMs = 5_000;
        public long backoffBaseMs = 30_000;
        public long backoffMaxMs = 300_000;
        public long meteredIntervalMs = 15 * 60_000;
        public long nextBatchDelayMs = 1_000;
        public int fullBatchDocuments = EventQueue.MAX_BATCH_DOCUMENTS;
        public int maxBatchDocuments = EventQueue.MAX_BATCH_DOCUMENTS;
        public long maxBatchBytes = EventQueue.MAX_BATCH_BYTES;
    }

    private final EventQueue queue;
    private final Documents documents;
    private final Transport transport;
    private final Conditions conditions;
    private final EventDocuments.Clock clock;
    private final Random random;
    private final Timing timing;
    private final ScheduledThreadPoolExecutor executor;

    // Touched only on the worker thread (and by tests that call flushOnce directly)
    private final List<String> pendingReports = new ArrayList<>();
    private int failures;
    private long lastMeteredSend;
    private long rejectedPending;
    private long rejectedFrom;
    private long rejectedTo;
    private int rejectedStatus;

    private volatile long sentDocuments;
    private volatile long rejectedDocuments;
    private volatile int failuresInRow;

    private ScheduledFuture<?> scheduled;
    private long scheduledAt;

    public ElkUploader(EventQueue queue, Documents documents, Transport transport, Conditions conditions,
                       EventDocuments.Clock clock, Random random, Timing timing) {
        this.queue = queue;
        this.documents = documents;
        this.transport = transport;
        this.conditions = conditions;
        this.clock = clock;
        this.random = random;
        this.timing = timing;
        this.executor = new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "impressbox-elk");
                t.setDaemon(true);
                return t;
            }
        });
        this.executor.setRemoveOnCancelPolicy(true);
    }

    // ---- public API ---------------------------------------------------------------------------------------------

    /** Starts the periodic flush. */
    public void start() {
        schedule(timing.intervalMs + jitter());
    }

    public void stop() {
        executor.shutdownNow();
    }

    /**
     * Queues one plain log line. Returns at once; the file write happens on the worker thread. The time is taken
     * now, not when the worker gets to it.
     */
    public void log(final String severity, final String message) {
        final long ts = clock.nowMs();
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    if (!conditions.enabled()) {
                        return;
                    }
                    queue.append(documents.current().plain(severity, message, ts, false));
                    afterAppend();
                }
            });
        } catch (RuntimeException rejected) {
            // stopped: the line is lost, which is fine at shutdown
        }
    }

    /**
     * Queues one structured event (docs/launcher-events.json). Same rules as {@link #log}: returns at once, the
     * time is taken now, the file write is on the worker thread.
     */
    public void event(final String type, final String severity, final String message,
                      final java.util.Map<String, ?> payload) {
        final long ts = clock.nowMs();
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    if (!conditions.enabled()) {
                        return;
                    }
                    queue.append(documents.current().event(type, severity, message, payload, ts, false));
                    afterAppend();
                }
            });
        } catch (RuntimeException rejected) {
            // stopped: the event is lost, which is fine at shutdown
        }
    }

    /**
     * Queues the long output of one command as launcher.diag.chunk documents (contract "Chunking"): one call, all
     * sections, in the order of {@code texts}. {@code truncated} names the sections that were cut to fit the command's
     * total. Runs the build and the file writes on the uploader's thread and waits for them (at most 60 s), so the
     * caller must not be that thread; the chunks are in the queue when this returns, before the command's result.
     *
     * @return section name to {chunks, data bytes} of what was queued; empty when the uploader is stopped or took too long
     */
    public java.util.Map<String, int[]> diag(final String diagId, final String cmd, final String actor,
                                             final java.util.Map<String, String> texts,
                                             final java.util.Set<String> truncated) {
        java.util.concurrent.Future<java.util.Map<String, int[]>> f;
        try {
            f = executor.submit(new java.util.concurrent.Callable<java.util.Map<String, int[]>>() {
                @Override
                public java.util.Map<String, int[]> call() {
                    java.util.Map<String, int[]> counts = new java.util.LinkedHashMap<>();
                    if (!conditions.enabled()) {
                        return counts;
                    }
                    for (java.util.Map.Entry<String, String> e : texts.entrySet()) {
                        List<BuiltDocument> chunks = documents.current().diagChunks(diagId, cmd, actor, e.getKey(),
                                e.getValue(), truncated.contains(e.getKey()));
                        for (BuiltDocument d : chunks) {
                            queue.append(d);
                        }
                        counts.put(e.getKey(), new int[]{chunks.size(),
                                EventDocuments.utf8Length(Redactor.redactText(e.getValue()))});
                    }
                    afterAppend();
                    return counts;
                }
            });
            return f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            return new java.util.LinkedHashMap<>();
        }
    }

    /** Documents of the queue delivered (2xx) since this object was made. */
    /**
     * Runs {@code task} on the uploader's own thread after {@code initialDelayMs} and then every {@code periodMs} (measured from the
     * end of the previous run). Used by the heartbeat, so no second always-running thread exists. A task that throws is run again at
     * the next period.
     */
    public void every(long initialDelayMs, long periodMs, final Runnable task) {
        try {
            executor.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    try {
                        task.run();
                    } catch (RuntimeException e) {
                        // keep the schedule alive
                    }
                }
            }, initialDelayMs, periodMs, TimeUnit.MILLISECONDS);
        } catch (RuntimeException rejected) {
            // stopped
        }
    }

    /** Documents waiting in the queue (for the heartbeat). */
    public int pendingDocuments() {
        return queue.size();
    }

    public long sentDocuments() {
        return sentDocuments;
    }

    /** Documents the server refused with a 4xx and that were dropped. */
    public long rejectedDocuments() {
        return rejectedDocuments;
    }

    /** Failed attempts since the last good one. */
    public int failuresInRow() {
        return failuresInRow;
    }

    // ---- one flush ----------------------------------------------------------------------------------------------

    /** One attempt: the whole decision. Public for tests; the worker thread calls it. */
    public Outcome flushOnce() {
        if (!conditions.enabled()) {
            return Outcome.SKIPPED;
        }
        Network net = conditions.network();
        if (net == Network.OFFLINE) {
            return Outcome.SKIPPED;
        }
        long now = clock.nowMs();
        if (net == Network.METERED && lastMeteredSend != 0 && now - lastMeteredSend < timing.meteredIntervalMs) {
            return Outcome.SKIPPED;
        }
        reportDrops();
        EventQueue.Batch batch = queue.peekBatch(timing.maxBatchDocuments, timing.maxBatchBytes);
        if (batch.isEmpty() && pendingReports.isEmpty()) {
            return Outcome.IDLE;
        }
        int status;
        try {
            status = transport.post(gzip(ndjson(batch)));
        } catch (IOException | RuntimeException e) {
            return failed();
        }
        if (status >= 200 && status < 300) {
            queue.remove(batch.size());
            pendingReports.clear();
            sentDocuments += batch.size();
            failures = 0;
            failuresInRow = 0;
            if (net == Network.METERED) {
                lastMeteredSend = now;
            }
            reportRejected();
            return Outcome.SENT;
        }
        if (status >= 400 && status < 500 && status != 408 && status != 429) {
            queue.remove(batch.size());
            pendingReports.clear();
            rejectedDocuments += batch.size();
            if (rejectedPending == 0) {
                rejectedFrom = now;
            }
            rejectedPending += batch.size();
            rejectedTo = now;
            rejectedStatus = status;
            failures = 0;
            failuresInRow = 0;
            return Outcome.REJECTED;
        }
        return failed();
    }

    private Outcome failed() {
        failures++;
        failuresInRow = failures;
        return Outcome.RETRY;
    }

    /** Delay before the next try after n failures in a row: 30 s, 60 s, ... up to 300 s, plus up to 10 %. */
    long backoffMs(int failuresInARow) {
        long raw = timing.backoffBaseMs;
        for (int i = 1; i < failuresInARow && raw < timing.backoffMaxMs; i++) {
            raw *= 2;
        }
        raw = Math.min(raw, timing.backoffMaxMs);
        long extra = raw / 10;
        return raw + (extra > 0 ? (long) (random.nextDouble() * extra) : 0);
    }

    private long jitter() {
        return timing.jitterMs > 0 ? (long) (random.nextDouble() * timing.jitterMs) : 0;
    }

    private void reportDrops() {
        if (!queue.hasDropped()) {
            return;
        }
        List<DropInfo> drops = queue.takeDropped();
        for (DropInfo d : drops) {
            pendingReports.add(documents.current().eventsDropped(d.count, d.fromTs == 0 ? null : d.fromTs,
                    d.toTs == 0 ? null : d.toTs, d.reason).json);
        }
    }

    private void reportRejected() {
        if (rejectedPending == 0) {
            return;
        }
        pendingReports.add(documents.current().plain(EventDocuments.SEVERITY_WARN,
                "Log server refused " + rejectedPending + " documents (HTTP " + rejectedStatus + "), dropped",
                clock.nowMs(), false).json);
        rejectedPending = 0;
    }

    // ---- scheduling ---------------------------------------------------------------------------------------------

    private void afterAppend() {
        if (failures == 0 && queue.size() >= timing.fullBatchDocuments) {
            schedule(0);
        }
    }

    private synchronized void schedule(long delayMs) {
        long at = clock.nowMs() + delayMs;
        if (scheduled != null && !scheduled.isDone() && scheduledAt <= at) {
            return;
        }
        if (scheduled != null) {
            scheduled.cancel(false);
        }
        scheduledAt = at;
        try {
            scheduled = executor.schedule(new Runnable() {
                @Override
                public void run() {
                    runFlush();
                }
            }, delayMs, TimeUnit.MILLISECONDS);
        } catch (RuntimeException stopped) {
            scheduled = null;
        }
    }

    private void runFlush() {
        synchronized (this) {
            scheduled = null; // this run is the scheduled one; the next is planned below
        }
        long delay;
        try {
            Outcome o = flushOnce();
            switch (o) {
                case SENT:
                    delay = queue.size() > 0 || !pendingReports.isEmpty() ? timing.nextBatchDelayMs : timing.intervalMs + jitter();
                    break;
                case RETRY:
                    delay = backoffMs(failures);
                    break;
                default:
                    delay = timing.intervalMs + jitter();
            }
        } catch (RuntimeException e) {
            failures++;
            failuresInRow = failures;
            delay = backoffMs(failures);
        }
        schedule(delay);
    }

    // Reports first, then the documents: the log server shows them in this order for equal times
    private byte[] ndjson(EventQueue.Batch batch) {
        StringBuilder sb = new StringBuilder();
        for (String r : pendingReports) {
            sb.append(r).append('\n');
        }
        for (String d : batch.documents) {
            sb.append(d).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length / 4 + 64);
        try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
            gz.write(data);
        }
        return bos.toByteArray();
    }
}
