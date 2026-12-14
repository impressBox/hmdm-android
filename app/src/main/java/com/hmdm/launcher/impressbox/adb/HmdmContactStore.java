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

import com.hmdm.launcher.impressbox.command.StateFiles;

import java.io.File;

/**
 * When HMDM last answered (a configuration update or a device info upload that succeeded), kept on disk so the dead-man
 * rule survives a restart. Written at most once a minute. The first read of an unknown time starts the clock now (a
 * fresh install is not "silent for 6 hours"). A time in the future (the clock went back) counts as now.
 */
public final class HmdmContactStore {

    private static final long WRITE_EVERY_MS = 60_000;

    private final File file;
    private long cached = -1;
    private long lastWriteMs = -1;

    public HmdmContactStore(File file) {
        this.file = file;
    }

    /** HMDM answered at {@code nowMs}. A clock that is not set yet is ignored. */
    public synchronized void touch(long nowMs) {
        if (nowMs < DeadManRule.PLAUSIBLE_CLOCK_MS) {
            return;
        }
        if (lastWriteMs >= 0 && nowMs >= lastWriteMs && nowMs - lastWriteMs < WRITE_EVERY_MS) {
            cached = nowMs;
            return;
        }
        if (StateFiles.writeAtomic(file, Long.toString(nowMs))) {
            lastWriteMs = nowMs;
        }
        cached = nowMs;
    }

    /** The last contact in epoch ms (never after {@code nowMs}). */
    public synchronized long last(long nowMs) {
        if (cached < 0) {
            String text = StateFiles.read(file);
            long v = -1;
            if (text != null) {
                try {
                    v = Long.parseLong(text.trim());
                } catch (NumberFormatException e) {
                    v = -1;
                }
            }
            if (v < DeadManRule.PLAUSIBLE_CLOCK_MS) {
                if (nowMs < DeadManRule.PLAUSIBLE_CLOCK_MS) {
                    return nowMs; // clock not set: nothing to start from yet
                }
                v = nowMs;
                StateFiles.writeAtomic(file, Long.toString(v));
                lastWriteMs = v;
            }
            cached = v;
        }
        return Math.min(cached, nowMs);
    }
}
