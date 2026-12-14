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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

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
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

/** ElkUploader against a real HTTP server on the loopback interface (JDK com.sun.net.httpserver). */
public class ElkUploaderTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private HttpServer server;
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
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                Request r = new Request();
                r.method = ex.getRequestMethod();
                r.path = ex.getRequestURI().getPath();
                r.contentType = ex.getRequestHeaders().getFirst("Content-Type");
                r.contentEncoding = ex.getRequestHeaders().getFirst("Content-Encoding");
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                int n;
                while ((n = ex.getRequestBody().read(b)) >= 0) {
                    bos.write(b, 0, n);
                }
                r.body = bos.toByteArray();
                requests.add(r);
                if (delayMs > 0) {
                    try {
                        Thread.sleep(delayMs);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                byte[] answer = "ok".getBytes(StandardCharsets.UTF_8);
                try {
                    ex.sendResponseHeaders(status, answer.length);
                    ex.getResponseBody().write(answer);
                } catch (IOException clientGone) {
                    // the client timed out
                } finally {
                    ex.close();
                }
            }
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/lb";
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
    public void tearDown() {
        server.stop(0);
    }

    private ElkUploader uploader(ElkUploader.Timing timing, int readTimeoutMs) {
        return new ElkUploader(queue, new ElkUploader.Documents() {
            @Override
            public EventDocuments current() {
                return docs;
            }
        }, new ElkHttpTransport(url, 2000, readTimeoutMs), new ElkUploader.Conditions() {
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
        assertEquals(ElkUploader.Outcome.SENT, u.flushOnce());
        String report = requests.get(2).ungzipped();
        assertTrue(report, report.contains("\"severity\":\"warn\""));
        assertTrue(report, report.contains("Log server refused 4 documents (HTTP 400)"));
        assertEquals(ElkUploader.Outcome.IDLE, u.flushOnce());
    }

    @Test
    public void everyOtherClientErrorIsFinalToo() {
        for (int code : new int[]{401, 403, 404, 413, 422}) {
            queue.append(docs.plain("info", "x"));
            status = code;
            ElkUploader u = uploader();
            assertEquals("HTTP " + code, ElkUploader.Outcome.REJECTED, u.flushOnce());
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

    @Test
    public void refusedConnectionKeepsTheBatch() throws IOException {
        fill(2);
        int port = server.getAddress().getPort();
        server.stop(0);
        url = "http://127.0.0.1:" + port + "/lb";
        ElkUploader u = uploader();
        assertEquals(ElkUploader.Outcome.RETRY, u.flushOnce());
        assertEquals(2, queue.size());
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
}
