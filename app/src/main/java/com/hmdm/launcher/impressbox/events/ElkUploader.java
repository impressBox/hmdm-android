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
 * - 400, 413, 422: the server will not accept this batch, a retry would fail the same way. The batch is dropped and
 *   counted; the next POST carries one warn line that says how many were refused.
 * - Everything else (5xx, 401, 403, 404 which a deploy or proxy can answer for a while, 408, 429, other codes,
 *   timeouts and I/O errors): the batch stays; wait 30 s, then double up to 300 s, plus up to 10 % of random delay,
 *   so a fleet that lost the server does not come back in step.
 * - Normal cadence 60 s plus up to 5 s of random delay; a full batch waiting is followed by the next one after 1 s;
 *   50 documents waiting start a flush at once (unless the last attempt failed), but not more often than every
 *   {@link Timing#immediateMinGapMs}.
 * - Callers hand lines over through a bounded counter ({@link Timing#maxHandOffs}); a line that finds it full is
 *   dropped and counted into the drop report.
 * - Offline: nothing is sent. Metered network: at most one batch per 15 minutes.
 * - Queue overflow is reported ahead of the next batch as launcher.events.dropped (EventQueue.takeDropped). There is
 *   one cumulative report per reason (counts and time range merged), built again for every POST and counted in the
 *   batch's byte and document budget. It is not put into the queue (a full queue would cut one more document for
 *   it): it rides in front of the next POST, and in front of every retry, until a POST is answered.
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
        /** Least time between two flushes started by "enough documents waiting". */
        public long immediateMinGapMs = 5_000;
        /** Lines handed to the worker and not yet taken; more are dropped and counted. */
        public int maxHandOffs = 1000;
        /** How long diag() waits for the uploader's thread. */
        public long diagWaitMs = 60_000;
    }

    /** Builds the queue; called once, on the uploader's own thread (the first thing it does after {@link #start}). */
    public interface QueueFactory {
        EventQueue create();
    }

    /** Key of the map {@link #diag} returns when the uploader did not answer in time (the chunks may still arrive). */
    public static final String DIAG_TIMED_OUT = "(timed out)";

    private final QueueFactory queueFactory;
    private volatile EventQueue queue; // set once, on the worker thread
    private boolean queueFailed;
    private final Documents documents;
    private final Transport transport;
    private final Conditions conditions;
    private final EventDocuments.Clock clock;
    private final Random random;
    private final Timing timing;
    private final ScheduledThreadPoolExecutor executor;

    // Touched only on the worker thread (and by tests that call flushOnce directly)
    private final java.util.Map<String, long[]> pendingDrops = new java.util.LinkedHashMap<>(); // reason: count, from, to
    private long lastFlushAt;
    private int failures;
    private long lastMeteredSend;
    private long rejectedPending;
    private long rejectedFrom;
    private long rejectedTo;
    private int rejectedStatus;

    // Lines refused at the hand-off (any thread)
    private final java.util.concurrent.atomic.AtomicInteger handOffs = new java.util.concurrent.atomic.AtomicInteger();
    private final Object handOffLock = new Object();
    private long handOffDropped;
    private long handOffFrom;
    private long handOffTo;
    private volatile long handOffDroppedTotal;

    private volatile long sentDocuments;
    private volatile long rejectedDocuments;
    private volatile int failuresInRow;

    private ScheduledFuture<?> scheduled;
    private long scheduledAt;

    public ElkUploader(final EventQueue queue, Documents documents, Transport transport, Conditions conditions,
                       EventDocuments.Clock clock, Random random, Timing timing) {
        this(new QueueFactory() {
            @Override
            public EventQueue create() {
                return queue;
            }
        }, documents, transport, conditions, clock, random, timing);
    }

    public ElkUploader(QueueFactory queueFactory, Documents documents, Transport transport, Conditions conditions,
                       EventDocuments.Clock clock, Random random, Timing timing) {
        this.queueFactory = queueFactory;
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
        try {
            executor.execute(new Runnable() { // first in line: lines handed over before this ran wait behind it
                @Override
                public void run() {
                    queue();
                }
            });
        } catch (RuntimeException rejected) {
            // stopped
        }
        schedule(timing.intervalMs + jitter());
    }

    /**
     * The queue, built on first use. Worker thread (and tests that call flushOnce directly). Null when it could not be
     * built (no storage): lines are then dropped and the uploader does nothing.
     */
    private EventQueue queue() {
        EventQueue q = queue;
        if (q == null && !queueFailed) {
            try {
                q = queueFactory.create();
            } catch (RuntimeException e) {
                q = null;
            }
            if (q == null) {
                queueFailed = true;
            }
            queue = q;
        }
        return q;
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
        if (!reserveHandOff(ts)) {
            return;
        }
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    handOffs.decrementAndGet();
                    EventQueue q = queue();
                    if (q == null || !conditions.enabled()) {
                        return;
                    }
                    q.append(documents.current().plain(severity, message, ts, false));
                    afterAppend();
                }
            });
        } catch (RuntimeException rejected) {
            handOffs.decrementAndGet();
            // stopped: the line is lost, which is fine at shutdown
        }
    }

    /**
     * Queues one structured event (docs/launcher-events.json). Same rules as {@link #log}: returns at once, the
     * time is taken now, the file write is on the worker thread.
     */
    public void event(final String type, final String severity, final String message,
                      final java.util.Map<String, ?> payload) {
        event(type, severity, message, payload, false);
    }

    /**
     * As above; with {@code keepWhenDisabled} the event goes into the local queue even while elk_enabled is off (it is
     * sent when the switch is turned on; the queue's own limits apply). For first aid, whose decisions must not be lost.
     */
    public void event(final String type, final String severity, final String message,
                      final java.util.Map<String, ?> payload, final boolean keepWhenDisabled) {
        final long ts = clock.nowMs();
        if (!reserveHandOff(ts)) {
            return;
        }
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    handOffs.decrementAndGet();
                    EventQueue q = queue();
                    if (q == null || (!keepWhenDisabled && !conditions.enabled())) {
                        return;
                    }
                    q.append(documents.current().event(type, severity, message, payload, ts, false));
                    afterAppend();
                }
            });
        } catch (RuntimeException rejected) {
            handOffs.decrementAndGet();
            // stopped: the event is lost, which is fine at shutdown
        }
    }

    /** Takes one place in the hand-off; when none is free the line is counted as dropped and false is returned. */
    private boolean reserveHandOff(long ts) {
        if (handOffs.incrementAndGet() <= timing.maxHandOffs) {
            return true;
        }
        handOffs.decrementAndGet();
        synchronized (handOffLock) {
            if (handOffDropped == 0) {
                handOffFrom = ts;
            }
            handOffTo = Math.max(handOffTo, ts);
            handOffDropped++;
            handOffDroppedTotal++;
        }
        return false;
    }

    /** Lines refused because the worker was too far behind (all time). */
    public long handOffDropped() {
        return handOffDroppedTotal;
    }

    /**
     * Queues the long output of one command as launcher.diag.chunk documents (contract "Chunking"): one call, all
     * sections, in the order of {@code texts}. {@code truncated} names the sections that were cut to fit the command's
     * total. Runs the build and the file writes on the uploader's thread and waits for them (at most {@link Timing#diagWaitMs}), so the
     * caller must not be that thread; the chunks are in the queue when this returns, before the command's result.
     *
     * @return section name to {chunks, data bytes} of what was queued; empty when the uploader is stopped or refused the work;
     *         a single {@link #DIAG_TIMED_OUT} entry when it did not answer in time (the chunks may still arrive)
     */
    public java.util.Map<String, int[]> diag(final String diagId, final String cmd, final String actor,
                                             final java.util.Map<String, String> texts,
                                             final java.util.Set<String> truncated) {
        final long ts = clock.nowMs();
        if (!reserveHandOff(ts)) {
            return new java.util.LinkedHashMap<>();
        }
        java.util.concurrent.Future<java.util.Map<String, int[]>> f;
        try {
            f = executor.submit(new java.util.concurrent.Callable<java.util.Map<String, int[]>>() {
                @Override
                public java.util.Map<String, int[]> call() {
                    handOffs.decrementAndGet();
                    java.util.Map<String, int[]> counts = new java.util.LinkedHashMap<>();
                    EventQueue q = queue();
                    if (q == null || !conditions.enabled()) {
                        return counts;
                    }
                    for (java.util.Map.Entry<String, String> e : texts.entrySet()) {
                        List<BuiltDocument> chunks = documents.current().diagChunks(diagId, cmd, actor, e.getKey(),
                                e.getValue(), truncated.contains(e.getKey()));
                        for (BuiltDocument d : chunks) {
                            q.append(d);
                        }
                        counts.put(e.getKey(), new int[]{chunks.size(),
                                EventDocuments.utf8Length(Redactor.redactText(e.getValue()))});
                    }
                    afterAppend();
                    return counts;
                }
            });
        } catch (RuntimeException rejected) {
            handOffs.decrementAndGet();
            return new java.util.LinkedHashMap<>();
        }
        try {
            return f.get(timing.diagWaitMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException late) {
            // the task still runs and may queue the chunks later: say so, do not claim that nothing was read
            java.util.Map<String, int[]> marker = new java.util.LinkedHashMap<>();
            marker.put(DIAG_TIMED_OUT, new int[]{0, 0});
            return marker;
        } catch (Exception e) {
            return new java.util.LinkedHashMap<>();
        }
    }

    /** Documents of the queue delivered (2xx) since this object was made. */
    /** Documents waiting in the queue (for the heartbeat). */
    public int pendingDocuments() {
        EventQueue q = queue;
        return q == null ? 0 : q.size();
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
        if (queue() == null || !conditions.enabled()) {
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
        collectDrops();
        List<String> reports = buildReports();
        long reportBytes = 0;
        for (String r : reports) {
            reportBytes += EventDocuments.utf8Length(r) + 1L;
        }
        // the reports are part of the batch: they use its document and byte budget
        EventQueue.Batch batch = queue.peekBatch(Math.max(1, timing.maxBatchDocuments - reports.size()),
                Math.max(1, timing.maxBatchBytes - reportBytes));
        if (batch.isEmpty() && reports.isEmpty()) {
            return Outcome.IDLE;
        }
        long reportedRejected = rejectedPending;
        lastFlushAt = now;
        int status;
        try {
            status = transport.post(gzip(ndjson(reports, batch)));
        } catch (IOException | RuntimeException e) {
            return failed();
        }
        if (status >= 200 && status < 300) {
            queue.remove(batch.size());
            pendingDrops.clear();
            queue.acknowledgeDropped(); // only now are the drop counts given up in the file (review N12)
            rejectedPending -= reportedRejected;
            sentDocuments += batch.size();
            failures = 0;
            failuresInRow = 0;
            if (net == Network.METERED) {
                lastMeteredSend = now;
            }
            return Outcome.SENT;
        }
        if (isFinalRefusal(status)) {
            queue.remove(batch.size());
            pendingDrops.clear();
            queue.acknowledgeDropped();
            rejectedPending -= reportedRejected;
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

    /**
     * The server will never take this batch: 400, 413, 422. 401, 403 and 404 are what a deploy, a proxy or a wrong
     * route answer for a while, so those batches wait with backoff like a 5xx.
     */
    static boolean isFinalRefusal(int status) {
        return status == 400 || status == 413 || status == 422;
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

    /** Merges what the queue dropped and what the hand-off refused into the cumulative counts. */
    private void collectDrops() {
        long refused = 0;
        long from = 0;
        long to = 0;
        synchronized (handOffLock) {
            if (handOffDropped > 0) {
                refused = handOffDropped;
                from = handOffFrom;
                to = handOffTo;
                handOffDropped = 0;
                handOffFrom = 0;
                handOffTo = 0;
            }
        }
        if (refused > 0) {
            // into the queue's own counts, so they are kept in its file until a 2xx like the rest
            queue.recordDropped(refused, from, to);
        }
        if (queue.hasDropped()) {
            for (DropInfo d : queue.takeDropped()) {
                mergeDrop(d.reason, d.count, d.fromTs, d.toTs);
            }
        }
    }

    private void mergeDrop(String reason, long count, long from, long to) {
        long[] c = pendingDrops.get(reason);
        if (c == null) {
            pendingDrops.put(reason, new long[]{count, from, to});
            return;
        }
        c[0] += count;
        if (from > 0 && (c[1] == 0 || from < c[1])) {
            c[1] = from;
        }
        c[2] = Math.max(c[2], to);
    }

    /** One drop report per reason and one "server refused" line, built from the cumulative counts. */
    private List<String> buildReports() {
        List<String> out = new ArrayList<>();
        for (java.util.Map.Entry<String, long[]> e : pendingDrops.entrySet()) {
            long[] c = e.getValue();
            out.add(documents.current().eventsDropped(c[0], c[1] == 0 ? null : c[1], c[2] == 0 ? null : c[2],
                    e.getKey()).json);
        }
        if (rejectedPending > 0) {
            out.add(documents.current().plain(EventDocuments.SEVERITY_WARN,
                    "Log server refused " + rejectedPending + " documents (HTTP " + rejectedStatus + "), dropped",
                    clock.nowMs(), false).json);
        }
        return out;
    }

    // ---- scheduling ---------------------------------------------------------------------------------------------

    private void afterAppend() {
        if (failures == 0 && queue.size() >= timing.fullBatchDocuments) {
            // not on every line of a log storm: at most one flush per immediateMinGapMs
            long wait = Math.max(0, timing.immediateMinGapMs - (clock.nowMs() - lastFlushAt));
            schedule(wait);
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
                    delay = queue.size() > 0 || rejectedPending > 0 || !pendingDrops.isEmpty() ? timing.nextBatchDelayMs : timing.intervalMs + jitter();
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
    private byte[] ndjson(List<String> reports, EventQueue.Batch batch) {
        StringBuilder sb = new StringBuilder();
        for (String r : reports) {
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
