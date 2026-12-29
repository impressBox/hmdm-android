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

package com.hmdm.launcher.impressbox.command.player;

/**
 * When the launcher last started the player (startPlayer, restartPlayer). A restart less than
 * {@link #MIN_RESTART_INTERVAL_SECONDS} after a start is RATE_LIMITED, so the player's own safe mode (it counts quick
 * restarts) is not triggered. Kept in memory: a launcher restart forgets it, which only makes a restart possible
 * sooner, the per-command limit on disk still holds.
 */
public final class PlayerStartLog {

    public static final long MIN_RESTART_INTERVAL_SECONDS = 120;

    private long lastStartSeconds = -1;

    public synchronized void started(long nowSeconds) {
        lastStartSeconds = nowSeconds;
    }

    /** Seconds to wait before a restart is allowed, 0 when it may run now. */
    public synchronized long restartWaitSeconds(long nowSeconds) {
        if (lastStartSeconds < 0) {
            return 0;
        }
        long wait = lastStartSeconds + MIN_RESTART_INTERVAL_SECONDS - nowSeconds;
        return Math.max(0, wait);
    }
}
