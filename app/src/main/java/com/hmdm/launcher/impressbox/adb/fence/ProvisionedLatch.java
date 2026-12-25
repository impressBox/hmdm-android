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

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * "The kiosk was locked" must reach the state file once. The file write is queued on the fence worker; when the worker
 * is replaced (a stuck run) a queued write is dropped without running. So the flag that stops later calls has two steps:
 * queued (a write is on its way) and done (the write ran). {@link #rearm} puts a dropped write back to "not queued", so
 * the next "kiosk locked" call queues it again. Pure Java.
 */
public final class ProvisionedLatch {

    private final AtomicBoolean queued = new AtomicBoolean();
    private final AtomicBoolean done = new AtomicBoolean();

    /** True for the caller that must queue the write now; false when it is already queued or done. Never blocks. */
    public boolean tryQueue() {
        return !done.get() && queued.compareAndSet(false, true);
    }

    /** The write ran. */
    public void done() {
        done.set(true);
    }

    /** The queue refused the write, or the worker was replaced and the queued write may be lost: allow a new try. */
    public void rearm() {
        if (!done.get()) {
            queued.set(false);
        }
    }

    public boolean isDone() {
        return done.get();
    }
}
