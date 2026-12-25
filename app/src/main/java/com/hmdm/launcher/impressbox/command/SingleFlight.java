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

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs one task at a time on a daemon thread of its own and never makes the caller wait: {@link #start} returns at once,
 * also when the task blocks forever. {@link #running} is true from before {@link #start} returns until the task ends, so a
 * hold rule can use it to keep a result back while the task still owns it.
 */
public final class SingleFlight {

    private final AtomicBoolean running = new AtomicBoolean();

    /** False (and the task is not started) when the previous task is still running. */
    public boolean start(final Runnable task, String threadName) {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    task.run();
                } finally {
                    running.set(false);
                }
            }
        }, threadName);
        t.setDaemon(true);
        try {
            t.start();
        } catch (Throwable e) {
            running.set(false);
            throw e;
        }
        return true;
    }

    public boolean running() {
        return running.get();
    }
}
