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
package com.hmdm.launcher.impressbox.adb.fence;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.LongSupplier;

/**
 * The fence's own single thread, kept apart from the shared ticker pool so that a root run of up to 30 seconds blocks
 * nothing else. A run that has been going for longer than {@code timeoutMs} counts as stuck: {@link #unstick} interrupts
 * it and starts a fresh thread, so the next run is not queued behind it. Pure Java (the clock is given), so it is tested
 * on the JVM.
 */
public final class FenceWorker {

    private final String name;
    private final long timeoutMs;
    private final LongSupplier clock;
    private ExecutorService executor;
    private long startedAt;
    private boolean running;
    private int generation;

    public FenceWorker(String name, long timeoutMs, LongSupplier clock) {
        this.name = name;
        this.timeoutMs = timeoutMs;
        this.clock = clock;
        this.executor = newExecutor();
    }

    private ExecutorService newExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    /** Queues the task on the worker thread. Never blocks. Returns null when the worker refused it. */
    public synchronized Future<?> submit(final Runnable task) {
        final int mine = generation;
        try {
            return executor.submit(() -> {
                begin(mine);
                try {
                    task.run();
                } finally {
                    end(mine);
                }
            });
        } catch (RuntimeException e) {
            return null;
        }
    }

    private synchronized void begin(int gen) {
        if (gen == generation) {
            running = true;
            startedAt = clock.getAsLong();
        }
    }

    private synchronized void end(int gen) {
        if (gen == generation) {
            running = false;
        }
    }

    /** True when a task has been running for longer than the timeout. */
    public synchronized boolean stuck() {
        return running && clock.getAsLong() - startedAt > timeoutMs;
    }

    /**
     * If the running task is stuck: interrupts it and moves to a new thread (tasks queued on the old one are dropped; the
     * triggers come again). Returns true when it did.
     */
    public synchronized boolean unstick() {
        if (!stuck()) {
            return false;
        }
        generation++;
        running = false;
        ExecutorService old = executor;
        executor = newExecutor();
        old.shutdownNow();
        return true;
    }

    public synchronized boolean running() {
        return running;
    }
}
