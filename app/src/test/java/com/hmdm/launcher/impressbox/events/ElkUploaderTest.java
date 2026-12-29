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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

/**
 * ElkUploader against a real HTTP server on the loopback interface. The server is a few lines on a ServerSocket:
 * the Android Gradle plugin does not put the JDK's com.sun.net.httpserver on the unit-test compile path.
 */
public class ElkUploaderTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ServerSocket server;
    private volatile boolean serverStopped;
    private String url;
    private final List<Request> requests = Collections.synchronizedList(new ArrayList<Request>());
    private volatile int status = 200;
    private volatile long delayMs = 0;

    private final AtomicLong now = new AtomicLong(1_797_235_200_000L);
    private volatile boolean enabled = true;
    private volatile ElkUploader.Network network = ElkUploader.Network.UNMETERED;

    private EventQueue queue;
    private EventDocuments docs;

    static final class Request {
        String method;
        String path;
        String contentType;
        String contentEncoding;
        byte[] body;

        String ungzipped() throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) >= 0) {
                    out.write(b, 0, n);
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    @Before
    public void setUp() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        serverStopped = false;
        final ServerSocket listening = server;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!serverStopped) {
                    try {
                        final Socket client = listening.accept();
                        Thread h = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                handle(client);
                            }
                        });
                        h.setDaemon(true);
                        h.start();
                    } catch (IOException closed) {
                        return;
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
        url = "http://127.0.0.1:" + server.getLocalPort() + "/lb";
        queue = new EventQueue(tmp.newFolder(), 1000, 1_000_000);
        docs = new EventDocuments("LAB_T1", "SER1", "6.39.2", new Sequence() {
            long n;

            @Override
            public long next() {
                return ++n;
            }
        }, new EventDocuments.Clock() {
            @Override
            public long nowMs() {
                return now.get();
            }
        }, TimeZone.getTimeZone("Europe/Vilnius"));
    }

    @After
    public void tearDown() throws IOException {
        stopServer();
    }

    private void stopServer() throws IOException {
        serverStopped = true;
        server.close();
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') {
            if (c != '\r') {
                sb.append((char) c);
            }
        }
        return sb.toString();
    }

    private void handle(Socket client) {
        try (Socket s = client) {
            InputStream in = s.getInputStream();
            String[] first = readLine(in).split(" ");
            Request r = new Request();
            r.method = first[0];
            r.path = first.length > 1 ? first[1] : "";
            int length = 0;
            String line;
            while (!(line = readLine(in)).isEmpty()) {
                int i = line.indexOf(':');
                String name = line.substring(0, i).trim().toLowerCase(java.util.Locale.ROOT);
                String value = line.substring(i + 1).trim();
                if (name.equals("content-length")) {
                    length = Integer.parseInt(value);
                } else if (name.equals("content-type")) {
                    r.contentType = value;
                } else if (name.equals("content-encoding")) {
                    r.contentEncoding = value;
                }
            }
            byte[] body = new byte[length];
            int off = 0;
            while (off < length) {
                int n = in.read(body, off, length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            r.body = body;
            requests.add(r);
            if (delayMs > 0) {
                Thread.sleep(delayMs);
            }
            String head = "HTTP/1.1 " + status + " X\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok";
            s.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
        } catch (IOException | InterruptedException clientGone) {
            // the client timed out or the test ended
        }
    }

    private ElkUploader uploader(ElkUploader.Timing timing, int readTimeoutMs) {
        return uploader(timing, new ElkHttpTransport(url, 2000, readTimeoutMs));
    }

    private ElkUploader uploader(ElkUploader.Timing timing, ElkUploader.Transport transport) {
        return uploader(timing, transport, new ElkUploader.QueueFactory() {
            @Override
            public EventQueue create() {
                return queue;
            }
        });
    }

    private ElkUploader uploader(ElkUploader.Timing timing, ElkUploader.Transport transport,
                                 ElkUploader.QueueFactory factory) {
        return new ElkUploader(factory, new ElkUploader.Documents() {
            @Override
            public EventDocuments current() {
                return docs;
            }
        }, transport, new ElkUploader.Conditions() {
            @Override
            public boolean enabled() {
                return enabled;
            }

            @Override
            public ElkUploader.Network network() {
                return network;
            }
        }, new EventDocuments.Clock() {
            @Override
            public long nowMs() {
                return now.get();
            }
        }, new Random(7), timing);
    }

    private ElkUploader uploader() {
        return uploader(new ElkUploader.Timing(), 5000);
    }

    private void fill(int n) {
        for (int i = 0; i < n; i++) {
            queue.append(docs.plain("info", "line " + i));
        }
    }

    // ---- success and wire format --------------------------------------------------------------------------------

    @Test
    public void successSendsGzipNdjsonAndRemovesTheBatch() throws IOException {
        fill(3);
        ElkUploader u = uploader();
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertEquals(0, queue.size());
        assertEquals(3, u.sentDocuments());
        assertEquals(1, requests.size());
        Request r = requests.get(0);
        assertEquals("POST", r.method);
        assertEquals("/lb", r.path);
        assertEquals("application/x-ndjson", r.contentType);
        assertEquals("gzip", r.contentEncoding);
        String text = r.ungzipped();
        String[] lines = text.split("\n");
        assertEquals(3, lines.length);
        assertTrue(text.endsWith("\n"));
        assertTrue(lines[0].contains("\"message\":\"line 0\""));
        assertTrue(lines[2].contains("\"message\":\"line 2\""));
        assertTrue(lines[0].startsWith("{\"source\":\"hmdm-launcher\""));
    }

    @Test
    public void emptyQueueSendsNothing() {
        assertEquals(ElkUploader.Outcome.IDLE, uploader().flushOnce());
        assertEquals(0, requests.size());
    }

    @Test
    public void batchIsBoundedByDocumentCount() throws IOException {
        fill(120);
        ElkUploader u = uploader();
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertEquals(70, queue.size());
        assertEquals(50, requests.get(0).ungzipped().split("\n").length);
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertEquals(0, queue.size());
        assertEquals(3, requests.size());
        assertEquals(20, requests.get(2).ungzipped().split("\n").length);
    }

    @Test
    public void batchIsBoundedByBytes() throws IOException {
        char[] big = new char[3000];
        java.util.Arrays.fill(big, 'x');
        for (int i = 0; i < 400; i++) {
            queue.append(docs.plain("info", new String(big)));
        }
        ElkUploader u = uploader();
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        String body = requests.get(0).ungzipped();
        assertTrue(body.getBytes(StandardCharsets.UTF_8).length <= EventQueue.MAX_BATCH_BYTES);
        assertTrue(queue.size() > 0);
    }

    @Test
    public void documentsAreSentInQueueOrderAcrossBatches() throws IOException {
        fill(75);
        ElkUploader u = uploader();
        u.flushOnce();
        u.flushOnce();
        String all = requests.get(0).ungzipped() + requests.get(1).ungzipped();
        String[] lines = all.split("\n");
        assertEquals(75, lines.length);
        for (int i = 0; i < 75; i++) {
            assertTrue(lines[i], lines[i].contains("\"message\":\"line " + i + "\""));
        }
    }

    // ---- 4xx ----------------------------------------------------------------------------------------------------

    @Test
    public void clientErrorDropsTheBatchAndCountsIt() throws IOException {
        fill(4);
        status = 400;
        ElkUploader u = uploader();
        assertEquals(ElkUploader.Outcome.REJECTED, u.flushOnce());
        assertEquals(0, queue.size());
        assertEquals(4, u.rejectedDocuments());
        assertEquals(0, u.sentDocuments());
        assertEquals(0, u.failuresInRow());
        assertEquals(1, requests.size());
        // the next delivered batch is followed by one line that tells how many were refused
        status = 200;
        fill(1);
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertEquals(0, queue.size());
        String report = requests.get(1).ungzipped();
        assertTrue(report, report.contains("\"severity\":\"warn\""));
        assertTrue(report, report.contains("Log server refused 4 documents (HTTP 400)"));
        assertEquals(ElkUploader.Outcome.IDLE, u.flushOnce());
        assertEquals(2, requests.size());
    }

    @Test
    public void only400And413And422AreFinal() {
        for (int code : new int[]{400, 413, 422}) {
            queue.append(docs.plain("info", "x"));
            status = code;
            ElkUploader u = uploader();
            assertEquals("HTTP " + code, ElkUploader.Outcome.REJECTED, u.flushOnce());
            assertEquals(0, queue.size());
        }
    }

    @Test
    public void deployAndProxyAnswersAreRetriedWithBackoffNotDropped() {
        for (int code : new int[]{401, 403, 404, 405, 410}) {
            fill(3);
            status = code;
            ElkUploader u = uploader();
            assertEquals("HTTP " + code, ElkUploader.Outcome.RETRY, u.flushOnce());
            assertEquals(3, queue.size());
            assertEquals(1, u.failuresInRow());
            assertEquals(0, u.rejectedDocuments());
            status = 200;
            assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
            assertEquals(0, queue.size());
        }
    }

    @Test
    public void tooManyRequestsAndRequestTimeoutAreRetried() {
        for (int code : new int[]{408, 429}) {
            fill(2);
            status = code;
            ElkUploader u = uploader();
            assertEquals("HTTP " + code, ElkUploader.Outcome.RETRY, u.flushOnce());
            assertEquals(2, queue.size());
            assertEquals(0, u.rejectedDocuments());
            queue.remove(2);
        }
    }

    // ---- 5xx, timeout, refused connection -----------------------------------------------------------------------

    @Test
    public void serverErrorKeepsTheBatchAndRetriesTheSameDocuments() throws IOException {
        fill(3);
        status = 503;
        ElkUploader u = uploader();
        assertEquals(ElkUploader.Outcome.RETRY, u.flushOnce());
        assertEquals(3, queue.size());
        assertEquals(1, u.failuresInRow());
        assertEquals(ElkUploader.Outcome.RETRY, u.flushOnce());
        assertEquals(2, u.failuresInRow());
        status = 200;
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertEquals(0, queue.size());
        assertEquals(0, u.failuresInRow());
        assertEquals(requests.get(0).ungzipped(), requests.get(2).ungzipped());
    }

    @Test
    public void timeoutKeepsTheBatch() {
        fill(2);
        delayMs = 1500;
        ElkUploader u = uploader(new ElkUploader.Timing(), 300);
        assertEquals(ElkUploader.Outcome.RETRY, u.flushOnce());
        assertEquals(2, queue.size());
        assertEquals(1, u.failuresInRow());
    }

    /**
     * The transport fails the way a refused connection does (java.net.ConnectException). It used to close the fake
     * server and connect to its old port, which is not deterministic: the kernel can hand that port to another
     * socket, and a client whose own ephemeral port equals the target port connects to itself (TCP simultaneous
     * open), so the "refused" connection sometimes succeeded (CI run 49266376354).
     */
    @Test
    public void refusedConnectionKeepsTheBatch() {
        fill(2);
        ElkUploader u = uploader(new ElkUploader.Timing(), new ElkUploader.Transport() {
            @Override
            public int post(byte[] gzipBody) throws IOException {
                throw new java.net.ConnectException("Connection refused");
            }
        });
        assertEquals(ElkUploader.Outcome.RETRY, u.flushOnce());
        assertEquals(2, queue.size());
        assertEquals(1, u.failuresInRow());
        assertEquals(0, requests.size());
    }

    @Test
    public void diagQueuesTheChunksOfEverySectionInOrder() {
        // 5000 lines of 100 bytes: 1024 lines fill a chunk (102 400 bytes), so 5 chunks. Lines are short on purpose:
        // the Redactor's name=value pattern is quadratic in the length of one unbroken word.
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            for (int j = 0; j < 99; j++) {
                big.append('b');
            }
            big.append('\n');
        }
        java.util.Map<String, String> texts = new java.util.LinkedHashMap<>();
        texts.put("status", "ok\n");
        texts.put("logcatOwn", big.toString());
        java.util.Set<String> cut = new java.util.HashSet<>();
        cut.add("logcatOwn");
        java.util.Map<String, int[]> counts = uploader().diag("cmd-9", "collectDiag", "user:1", texts, cut);
        assertEquals(1, counts.get("status")[0]);
        assertEquals(3, counts.get("status")[1]);
        assertEquals(5, counts.get("logcatOwn")[0]);
        assertEquals(500_000, counts.get("logcatOwn")[1]);
        assertEquals(6, queue.size());
        assertTrue(queue.peekBatch(10, 10_000_000).documents.get(1).contains("sectionTruncated"));
    }

    @Test
    public void backoffDoublesFromThirtyToThreeHundredSecondsWithJitter() {
        ElkUploader u = uploader();
        long[] base = {30_000, 60_000, 120_000, 240_000, 300_000, 300_000, 300_000};
        for (int i = 0; i < base.length; i++) {
            long d = u.backoffMs(i + 1);
            assertTrue("failure " + (i + 1) + ": " + d, d >= base[i] && d <= base[i] + base[i] / 10);
        }
        // jitter really varies
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (int i = 0; i < 20; i++) {
            seen.add(u.backoffMs(1));
        }
        assertTrue(seen.size() > 5);
    }

    // ---- switch, offline, metered -------------------------------------------------------------------------------

    @Test
    public void disabledSendsNothingAndKeepsTheQueue() {
        fill(2);
        enabled = false;
        assertEquals(ElkUploader.Outcome.SKIPPED, uploader().flushOnce());
        assertEquals(2, queue.size());
        assertEquals(0, requests.size());
    }

    @Test
    public void offlineSendsNothing() {
        fill(2);
        network = ElkUploader.Network.OFFLINE;
        ElkUploader u = uploader();
        assertEquals(ElkUploader.Outcome.SKIPPED, u.flushOnce());
        assertEquals(0, requests.size());
        assertEquals(0, u.failuresInRow());
        network = ElkUploader.Network.UNMETERED;
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
    }

    @Test
    public void meteredNetworkGetsOneBatchPerQuarterHour() {
        fill(120);
        network = ElkUploader.Network.METERED;
        ElkUploader u = uploader();
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertEquals(ElkUploader.Outcome.SKIPPED, u.flushOnce());
        now.addAndGet(14 * 60_000L);
        assertEquals(ElkUploader.Outcome.SKIPPED, u.flushOnce());
        now.addAndGet(61_000L);
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertEquals(2, requests.size());
        // back on an unmetered network there is no wait
        network = ElkUploader.Network.UNMETERED;
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
    }

    // ---- queue overflow -----------------------------------------------------------------------------------------

    @Test
    public void overflowIsReportedAheadOfTheNextBatch() throws IOException {
        queue = new EventQueue(tmp.newFolder(), 5, 1_000_000);
        fill(8);
        assertTrue(queue.hasDropped());
        ElkUploader u = uploader();
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertFalse(queue.hasDropped());
        String[] lines = requests.get(0).ungzipped().split("\n");
        // the report first, then the 5 kept documents; the report did not push another document out of the queue
        assertEquals(6, lines.length);
        assertTrue(lines[0], lines[0].contains("launcher.events.dropped"));
        assertTrue(lines[0], lines[0].contains("queueFull"));
        assertTrue(lines[0], lines[0].contains("3 oldest documents dropped"));
        assertTrue(lines[1], lines[1].contains("\"message\":\"line 3\""));
        assertEquals(0, queue.size());
        assertEquals(ElkUploader.Outcome.IDLE, u.flushOnce());
    }

    @Test
    public void overflowReportSurvivesAFailedAttempt() throws IOException {
        queue = new EventQueue(tmp.newFolder(), 5, 1_000_000);
        fill(8);
        ElkUploader u = uploader();
        status = 500;
        assertEquals(ElkUploader.Outcome.RETRY, u.flushOnce());
        status = 200;
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        String retry = requests.get(1).ungzipped();
        assertTrue(retry.split("\n")[0].contains("launcher.events.dropped"));
        assertEquals(retry.indexOf("launcher.events.dropped"), retry.lastIndexOf("launcher.events.dropped"));
        assertEquals(ElkUploader.Outcome.IDLE, u.flushOnce());
    }

    @Test
    public void dropCountsSurviveARestartBetweenTheFlushAndTheAnswer() throws IOException {
        java.io.File folder = tmp.newFolder();
        queue = new EventQueue(folder, 5, 1_000_000);
        fill(8); // 3 documents dropped
        ElkUploader u = uploader();
        status = 503;
        assertEquals(ElkUploader.Outcome.RETRY, u.flushOnce());
        // the launcher is restarted before the log server answers 2xx: a new queue from the same file
        queue = new EventQueue(folder, 5, 1_000_000);
        assertTrue(queue.hasDropped());
        ElkUploader after = uploader();
        status = 200;
        assertEquals(ElkUploader.Outcome.SENT, after.flushOnce());
        String first = requests.get(requests.size() - 1).ungzipped().split("\n")[0];
        assertTrue(first, first.contains("launcher.events.dropped"));
        assertTrue(first, first.contains("3 oldest documents dropped"));
        // acknowledged now: another restart does not report them again
        assertFalse(new EventQueue(folder, 5, 1_000_000).hasDropped());
    }

    @Test
    public void dropCountsAreGivenUpWhenTheServerRefusesTheBatchForGood() throws IOException {
        java.io.File folder = tmp.newFolder();
        queue = new EventQueue(folder, 5, 1_000_000);
        fill(8);
        ElkUploader u = uploader();
        status = 400;
        assertEquals(ElkUploader.Outcome.REJECTED, u.flushOnce());
        assertFalse(new EventQueue(folder, 5, 1_000_000).hasDropped());
    }

    @Test
    public void manyFailedAttemptsKeepOneCumulativeReportThatIsCountedInTheBatch() throws IOException {
        queue = new EventQueue(tmp.newFolder(), 5, 1_000_000);
        ElkUploader.Timing t = new ElkUploader.Timing();
        t.maxBatchBytes = 3000;
        ElkUploader u = uploader(t, 5000);
        status = 503;
        for (int round = 0; round < 40; round++) {
            fill(4); // the queue holds 5: every round drops some
            assertEquals(ElkUploader.Outcome.RETRY, u.flushOnce());
        }
        status = 200;
        int before = requests.size();
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        Request last = requests.get(before);
        String body = last.ungzipped();
        assertEquals("one report, not one per attempt", 1, count(body, "launcher.events.dropped\""));
        assertTrue(body.getBytes(StandardCharsets.UTF_8).length <= 3000);
        // every attempt carried at most the one report, never a growing list
        for (Request r : requests) {
            assertTrue(count(r.ungzipped(), "Event queue full") <= 1);
        }
        // the count in it is the total of all rounds: 160 appended, 5 kept at the end
        assertTrue(body, body.contains("Event queue full: 155 oldest documents dropped"));
    }

    private static int count(String text, String what) {
        int n = 0;
        for (int i = text.indexOf(what); i >= 0; i = text.indexOf(what, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    public void lineHandOffIsBoundedAndTheRefusedLinesAreReported() throws Exception {
        ElkUploader.Timing t = fast();
        t.maxHandOffs = 10;
        final java.util.concurrent.CountDownLatch running = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        final ElkUploader u = uploader(t, new ElkHttpTransport(url, 2000, 5000), new ElkUploader.QueueFactory() {
            @Override
            public EventQueue create() {
                running.countDown();
                try {
                    release.await(20, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    // test over
                }
                return queue;
            }
        });
        u.log("info", "storm first"); // the worker is stuck building the queue (a slow disk), like in a 40 s HTTP stall
        assertTrue(running.await(5, java.util.concurrent.TimeUnit.SECONDS));
        for (int i = 1; i < 100; i++) {
            u.log("info", "storm " + i);
        }
        assertEquals(89, u.handOffDropped()); // the first line left the hand-off when the worker took it
        release.countDown();
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return queue.size() == 11;
            }
        }, 5000));
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        String body = requests.get(0).ungzipped();
        assertTrue(body, body.split("\n")[0].contains("launcher.events.dropped"));
        assertTrue(body, body.split("\n")[0].contains("\\\"dropped\\\":89"));
        assertTrue(body.split("\n")[0].contains("queueFull"));
        // the places are free again
        u.log("info", "after the storm");
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return queue.size() == 1;
            }
        }, 5000));
        u.stop();
    }

    @Test
    public void immediateFlushIsRateLimited() throws Exception {
        ElkUploader.Timing t = fast();
        t.intervalMs = 600_000;
        t.nextBatchDelayMs = 600_000;
        t.immediateMinGapMs = 600_000;
        final ElkUploader u = uploader(t, 5000);
        u.start();
        for (int i = 0; i < 50; i++) {
            u.log("info", "first " + i);
        }
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return u.sentDocuments() == 50;
            }
        }, 10_000));
        for (int i = 0; i < 120; i++) {
            u.log("info", "second " + i); // 50 or more waiting, but the last flush was just now
        }
        Thread.sleep(400);
        assertEquals(1, requests.size());
        assertEquals(120, queue.size());
        u.stop();
    }

    // ---- worker thread ------------------------------------------------------------------------------------------

    private static ElkUploader.Timing fast() {
        ElkUploader.Timing t = new ElkUploader.Timing();
        t.intervalMs = 50;
        t.jitterMs = 0;
        t.nextBatchDelayMs = 10;
        t.backoffBaseMs = 60;
        t.backoffMaxMs = 200;
        return t;
    }

    private boolean waitFor(java.util.concurrent.Callable<Boolean> c, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (c.call()) {
                return true;
            }
            Thread.sleep(10);
        }
        return c.call();
    }

    @Test
    public void workerSendsLinesFromLogWithoutBlockingTheCaller() throws Exception {
        delayMs = 200;
        final ElkUploader u = uploader(fast(), 5000);
        u.start();
        long t0 = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            u.log("info", "worker line " + i);
        }
        long callerMs = (System.nanoTime() - t0) / 1_000_000;
        assertTrue("log() took " + callerMs + " ms", callerMs < 150);
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return u.sentDocuments() == 20;
            }
        }, 10_000));
        u.stop();
        assertEquals(0, queue.size());
    }

    @Test
    public void workerRetriesAfterServerErrorsAndThenDelivers() throws Exception {
        status = 500;
        final ElkUploader u = uploader(fast(), 5000);
        u.start();
        u.log("warn", "will arrive late");
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return requests.size() >= 3;
            }
        }, 10_000));
        assertEquals(0, u.sentDocuments());
        status = 200;
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return u.sentDocuments() == 1;
            }
        }, 10_000));
        u.stop();
        assertEquals(0, queue.size());
    }

    @Test
    public void fiftyWaitingDocumentsStartAFlushAtOnce() throws Exception {
        ElkUploader.Timing t = fast();
        t.intervalMs = 60_000; // the periodic flush would not come in time
        final ElkUploader u = uploader(t, 5000);
        u.start();
        for (int i = 0; i < 50; i++) {
            u.log("info", "burst " + i);
        }
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return u.sentDocuments() == 50;
            }
        }, 10_000));
        u.stop();
    }

    @Test
    public void disabledSwitchStopsQueuingLines() throws Exception {
        enabled = false;
        final ElkUploader u = uploader(fast(), 5000);
        u.start();
        u.log("error", "nobody wants this");
        Thread.sleep(300);
        u.stop();
        assertEquals(0, queue.size());
        assertEquals(0, requests.size());
    }

    @Test
    public void linesBeforeTheQueueIsReadyWaitInMemoryAndAreKept() throws Exception {
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<String> builtOn = new java.util.concurrent.atomic.AtomicReference<>();
        ElkUploader.Timing slow = fast();
        slow.intervalMs = 600_000;
        final ElkUploader u = uploader(slow, new ElkHttpTransport(url, 2000, 5000), new ElkUploader.QueueFactory() {
            @Override
            public EventQueue create() {
                builtOn.set(Thread.currentThread().getName());
                try {
                    release.await(20, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    // test over
                }
                return queue;
            }
        });
        u.start();
        for (int i = 0; i < 5; i++) {
            u.log("info", "early " + i); // the caller never waits
        }
        u.event("launcher.test", "info", "early event", null);
        assertEquals(0, queue.size());
        assertEquals(0, u.pendingDocuments());
        release.countDown();
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return queue.size() >= 6;
            }
        }, 5000));
        assertEquals("impressbox-elk", builtOn.get());
        assertEquals(0, u.handOffDropped());
        u.stop();
    }

    @Test
    public void eventsKeptLocallyWhileTheSwitchIsOffAreNotSent() throws Exception {
        enabled = false;
        final ElkUploader u = uploader(fast(), 5000);
        u.event("launcher.firstaid.decision", "warn", "kept", null, true);
        u.event("launcher.test", "info", "not kept", null);
        u.log("info", "not kept either");
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return queue.size() == 1;
            }
        }, 5000));
        Thread.sleep(200);
        assertEquals(1, queue.size());
        assertEquals(ElkUploader.Outcome.SKIPPED, u.flushOnce());
        assertEquals(0, requests.size());
        enabled = true; // turned on later: the kept event goes out
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        assertTrue(requests.get(0).ungzipped().contains("kept"));
        u.stop();
    }

    @Test
    public void diagTimeoutReturnsTheMarkerNotAnEmptyResult() throws Exception {
        ElkUploader.Timing t = fast();
        t.diagWaitMs = 200;
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        final ElkUploader u = uploader(t, new ElkHttpTransport(url, 2000, 5000), new ElkUploader.QueueFactory() {
            @Override
            public EventQueue create() {
                try {
                    release.await(20, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    // test over
                }
                return queue;
            }
        });
        java.util.Map<String, String> texts = new java.util.LinkedHashMap<>();
        texts.put("logcat", "line one\nline two");
        java.util.Map<String, int[]> r = u.diag("d1", "collectDiag", "test", texts, new java.util.HashSet<String>());
        assertEquals(1, r.size());
        assertTrue(r.containsKey(ElkUploader.DIAG_TIMED_OUT));
        release.countDown(); // the work was not cancelled: the chunks arrive later
        assertTrue(waitFor(new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return queue.size() > 0;
            }
        }, 5000));
        u.stop();
    }
}
