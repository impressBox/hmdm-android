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

import com.hmdm.launcher.impressbox.command.CallerType;

/**
 * When a person last ran a player or shell command (startPlayer, restartPlayer, exec), by push or by the local API.
 * First aid keeps out of the way for {@link #GRACE_MS} afterwards: the person may be working on the player on purpose.
 * The clock is a monotonic one (not the wall clock), so a clock that steps does not shorten or lengthen the pause.
 */
public final class OperatorActivity {

    /** First aid stays quiet this long after an operator command. */
    public static final long GRACE_MS = 10 * 60_000L;

    private static final OperatorActivity SHARED = new OperatorActivity();

    public static OperatorActivity shared() {
        return SHARED;
    }

    private volatile boolean any;
    private volatile long lastMs;

    /** True for the commands that count: startPlayer, restartPlayer and exec from anyone but first aid. */
    public static boolean counts(String cmd, CallerType caller) {
        if (caller == null || caller == CallerType.FIRST_AID || cmd == null) {
            return false;
        }
        return "startPlayer".equals(cmd) || "restartPlayer".equals(cmd) || "exec".equals(cmd);
    }

    /** Called by the executor for every command it receives. */
    public void note(String cmd, CallerType caller) {
        if (counts(cmd, caller)) {
            noteAt(System.nanoTime() / 1_000_000L);
        }
    }

    public void noteAt(long monoMs) {
        lastMs = monoMs;
        any = true;
    }

    /** Milliseconds since the last operator command, null when there was none since the launcher started. */
    public Long agoMs() {
        return agoMs(System.nanoTime() / 1_000_000L);
    }

    public Long agoMs(long nowMonoMs) {
        return any ? Long.valueOf(Math.max(0, nowMonoMs - lastMs)) : null;
    }
}
