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
package com.hmdm.launcher.impressbox;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * The one periodic ticker of the launcher's own checks (status heartbeat, first aid). It belongs to the process, not to
 * the log uploader, so what must run does not depend on whether the log pipeline exists.
 *
 * Tasks are registered under a name; a second registration of the same name is ignored, and {@link #start} may be called
 * any number of times, so a task never ticks twice per period. A task registered before {@link #start} begins at
 * start; one registered later begins at once (its initial delay counted from the registration). Each task runs with a
 * fixed delay (never overlapping itself); two threads, so a slow check does not hold up the other task. A task that throws
 * is run again at the next period, whatever it threw (an Error from an odd vendor ROM included); the first failure of each
 * error class per task goes to the {@link ErrorListener}, so the schedule survives and the cause is not lost.
 */
public final class LauncherTicker {

    private static final LauncherTicker SHARED = new LauncherTicker();

    /** The launcher-wide ticker. Started once from App.onCreate. */
    public static LauncherTicker shared() {
        return SHARED;
    }

    /** Told once per task and error class when a task body threw. Called on the ticker thread; must not throw. */
    public interface ErrorListener {
        void onTaskError(String task, Throwable error);
    }

    private static final class Task {
        final String name;
        final java.util.Set<String> reportedClasses = new java.util.HashSet<>();
        final long initialDelayMs;
        final long periodMs;
        final Runnable body;

        Task(String name, long initialDelayMs, long periodMs, Runnable body) {
            this.name = name;
            this.initialDelayMs = initialDelayMs;
            this.periodMs = periodMs;
            this.body = body;
        }
    }

    private final Map<String, Task> tasks = new LinkedHashMap<>();
    private ScheduledThreadPoolExecutor executor;
    private boolean started;
    private volatile ErrorListener errorListener;

    public void setErrorListener(ErrorListener listener) {
        this.errorListener = listener;
    }

    public synchronized void register(String name, long initialDelayMs, long periodMs, Runnable body) {
        if (name == null || body == null || tasks.containsKey(name)) {
            return;
        }
        Task t = new Task(name, Math.max(0, initialDelayMs), Math.max(1, periodMs), body);
        tasks.put(name, t);
        if (started) {
            schedule(t);
        }
    }

    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        executor = new ScheduledThreadPoolExecutor(2, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "impressbox-ticker");
                t.setDaemon(true);
                return t;
            }
        });
        executor.setRemoveOnCancelPolicy(true);
        for (Task t : tasks.values()) {
            schedule(t);
        }
    }

    public synchronized void stop() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    public synchronized boolean isStarted() {
        return started;
    }

    private void schedule(final Task t) {
        try {
            executor.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    try {
                        t.body.run();
                    } catch (Throwable e) {
                        // keep the schedule alive: an uncaught Error would cancel this periodic task for good
                        reportOnce(t, e);
                    }
                }
            }, t.initialDelayMs, t.periodMs, TimeUnit.MILLISECONDS);
        } catch (RuntimeException rejected) {
            // stopped
        }
    }

    private void reportOnce(Task t, Throwable e) {
        boolean first;
        synchronized (t.reportedClasses) {
            first = t.reportedClasses.add(e.getClass().getName());
        }
        ErrorListener l = errorListener;
        if (first && l != null) {
            try {
                l.onTaskError(t.name, e);
            } catch (Throwable ignored) {
                // the report must never end the task either
            }
        }
    }
}
