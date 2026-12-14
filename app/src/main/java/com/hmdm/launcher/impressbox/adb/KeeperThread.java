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
package com.hmdm.launcher.impressbox.adb;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The one thread that applies the ADB policy (the "impressbox-adb" keeper thread). Pure Java, so the lock order has a JVM test.
 *
 * <p>LOCK ORDER (the only legal one):
 * <ol>
 *   <li>{@code AdbSessionManager.handleLock}: taken only by the push thread running an adbSession command. While it holds
 *       it, it may wait here ({@link #runAndWait}), but it holds no other lock while waiting.</li>
 *   <li>On the keeper thread: {@code AdbKeeper.ENSURE_LOCK}, then the manager monitor ({@code AdbSessionManager} synchronized
 *       methods), then the files. The manager monitor is a leaf: nothing under it waits for the keeper thread.</li>
 * </ol>
 * The main thread (config update, status read) takes none of these: it posts work with {@link #post} or reads a volatile
 * snapshot. A caller already on the keeper thread runs inline ({@link #onKeeperThread}).
 */
public final class KeeperThread {

    private final String name;
    private final Consumer<Throwable> errors;
    private ScheduledThreadPoolExecutor executor;
    private volatile Thread thread;

    public KeeperThread(String name, Consumer<Throwable> errors) {
        this.name = name;
        this.errors = errors;
    }

    public boolean onKeeperThread() {
        return thread != null && Thread.currentThread() == thread;
    }

    /** Runs {@code r} on the keeper thread after {@code delayMs}. Never blocks; starts the thread on first use. */
    public void post(Runnable r, long delayMs) {
        executor().schedule(guarded(r), Math.max(0, delayMs), TimeUnit.MILLISECONDS);
    }

    /**
     * Runs {@code r} on the keeper thread and waits for it, at most {@code timeoutMs}. On the keeper thread itself it runs
     * inline. Returns false when it did not finish in time (it may still run later). Never call this while holding the
     * manager monitor or ENSURE_LOCK.
     */
    public boolean runAndWait(Runnable r, long timeoutMs) {
        if (onKeeperThread()) {
            r.run();
            return true;
        }
        final CountDownLatch done = new CountDownLatch(1);
        executor().execute(guarded(() -> {
            try {
                r.run();
            } finally {
                done.countDown();
            }
        }));
        try {
            return done.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private Runnable guarded(final Runnable r) {
        return () -> {
            try {
                r.run();
            } catch (Throwable t) {
                errors.accept(t);
            }
        };
    }

    private synchronized ScheduledThreadPoolExecutor executor() {
        if (executor == null) {
            executor = new ScheduledThreadPoolExecutor(1, new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, name);
                    t.setDaemon(true);
                    thread = t;
                    return t;
                }
            });
        }
        return executor;
    }
}
