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


package com.hmdm.launcher.impressbox.command;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class ProcessGuardTest {

    /** A process whose output never ends until it is destroyed, like a wedged logcat. */
    private static final class HangingProcess extends Process {
        final CountDownLatch released = new CountDownLatch(1);
        volatile boolean destroyed;
        private final String firstBytes;

        HangingProcess(String firstBytes) {
            this.firstBytes = firstBytes;
        }

        private final InputStream in = new InputStream() {
            private int pos;

            @Override
            public int read() throws IOException {
                if (pos < firstBytes.length()) {
                    return firstBytes.charAt(pos++);
                }
                try {
                    released.await();
                } catch (InterruptedException e) {
                    throw new IOException("interrupted");
                }
                return -1;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int c = read();
                if (c < 0) {
                    return -1;
                }
                b[off] = (byte) c;
                return 1;
            }
        };

        @Override
        public OutputStream getOutputStream() {
            return null;
        }

        @Override
        public InputStream getInputStream() {
            return in;
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public void destroy() {
            destroyed = true;
            released.countDown();
        }
    }

    private static final class FinishedProcess extends Process {
        boolean destroyed;

        @Override
        public OutputStream getOutputStream() {
            return null;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream("line one\nline two\n".getBytes());
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public void destroy() {
            destroyed = true;
        }
    }

    @Test(timeout = 10_000)
    public void aStreamThatNeverEndsIsCutAtTheTimeoutAndTheProcessDestroyed() throws Exception {
        HangingProcess p = new HangingProcess("partial\n");
        long t0 = System.nanoTime();
        try {
            ProcessGuard.readText(p, 1000, 300);
            fail("expected a timeout");
        } catch (ProcessGuard.TimedOutException e) {
            assertTrue(e.getMessage().startsWith("timed out"));
        }
        assertTrue(p.destroyed);
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) < 5000);
    }

    @Test(timeout = 10_000)
    public void aStreamThatEndsInTimeIsReturnedAndNotDestroyedByTheWatchdog() throws Exception {
        FinishedProcess p = new FinishedProcess();
        assertEquals("line one\nline two\n", ProcessGuard.readText(p, 1000, 5000));
        Thread.sleep(50);
        assertTrue(!p.destroyed);
    }

    @Test(timeout = 10_000)
    public void aCustomReadingGetsTheSameWatchdog() throws Exception {
        HangingProcess p = new HangingProcess("");
        try {
            ProcessGuard.guard(p, 200, proc -> {
                int c = proc.getInputStream().read();
                return Integer.valueOf(c);
            });
            fail("expected a timeout");
        } catch (ProcessGuard.TimedOutException expected) {
            assertTrue(p.destroyed);
        }
    }

    @Test(timeout = 10_000)
    public void aFailureBeforeTheTimeoutKeepsItsOwnType() throws Exception {
        FinishedProcess p = new FinishedProcess();
        try {
            ProcessGuard.guard(p, 5000, proc -> {
                throw new IOException("boom");
            });
            fail("expected an IOException");
        } catch (ProcessGuard.TimedOutException e) {
            fail("not a timeout");
        } catch (IOException e) {
            assertEquals("boom", e.getMessage());
        }
    }
}
