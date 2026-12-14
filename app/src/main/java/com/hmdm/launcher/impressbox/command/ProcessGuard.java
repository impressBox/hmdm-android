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

import com.hmdm.launcher.impressbox.command.diag.CappedReader;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reads the output of a child process with a watchdog. A read on a process stream blocks for as long as the process
 * keeps the pipe open; a wedged tool would hold the calling thread for ever. At the timeout the watchdog destroys the
 * process and closes the stream, which ends the blocking read, and the caller gets {@link TimedOutException}.
 * Pure Java: tests use a fake {@link Process} whose stream never ends.
 */
public final class ProcessGuard {

    private ProcessGuard() {
    }

    /** What to do with the process while the watchdog is armed. */
    public interface Reading<T> {
        T read(Process p) throws IOException;
    }

    /** The process did not finish its output in time and was destroyed. */
    public static final class TimedOutException extends IOException {
        public TimedOutException(long timeoutMs) {
            super("timed out after " + (timeoutMs >= 1000 ? (timeoutMs / 1000) + " s" : timeoutMs + " ms"));
        }
    }

    /** Runs {@code reading} on the calling thread; destroys the process if it is still running at the timeout. */
    public static <T> T guard(Process p, long timeoutMs, Reading<T> reading) throws IOException {
        final AtomicBoolean fired = new AtomicBoolean();
        final CountDownLatch done = new CountDownLatch(1);
        Thread watchdog = new Thread(() -> {
            try {
                if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    fired.set(true);
                    try {
                        p.destroy();
                    } catch (RuntimeException ignored) {
                        // still close the stream below
                    }
                    try {
                        p.getInputStream().close();
                    } catch (IOException | RuntimeException ignored) {
                        // the destroy above is what ends the read
                    }
                }
            } catch (InterruptedException ignored) {
                // finished
            }
        }, "impressbox-process-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        T result;
        try {
            result = reading.read(p);
        } catch (IOException | RuntimeException e) {
            done.countDown();
            if (fired.get()) {
                throw new TimedOutException(timeoutMs);
            }
            throw e;
        }
        done.countDown();
        if (fired.get()) {
            throw new TimedOutException(timeoutMs);
        }
        return result;
    }

    /** The stdout text up to {@code capBytes} (see {@link CappedReader}); {@link TimedOutException} at the timeout. */
    public static String readText(Process p, int capBytes, long timeoutMs) throws IOException {
        return guard(p, timeoutMs, proc -> {
            InputStream in = proc.getInputStream();
            return CappedReader.read(in, capBytes);
        });
    }
}
