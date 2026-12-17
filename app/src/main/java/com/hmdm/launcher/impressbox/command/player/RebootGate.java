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
 * The rules of the {@code reboot} command that the executor does not know: a reboot that is already on its way, and the
 * 2-minute rule. The rule protects a player that is running (up, healthy, in front) and was started less than two
 * minutes ago; a player that is not running never blocks a reboot, because reboot is the way to revive a dead box.
 * Whether the boot can be confirmed afterwards (BOOT_COUNT or not) is no reason to refuse. The 3-per-24-hours limit is
 * the executor's.
 */
public final class RebootGate {

    /** Žilvaras's rule: at least two minutes of playback between reboots. The contract has no force argument. */
    public static final long MIN_PLAYBACK_MS = 120_000;

    public enum Kind { GO, REFUSED, FAILED }

    public static final class Verdict {
        public final Kind kind;
        public final String message;

        private Verdict(Kind kind, String message) {
            this.kind = kind;
            this.message = message;
        }

        public boolean go() {
            return kind == Kind.GO;
        }
    }

    private RebootGate() {
    }

    /**
     * @param playerRunning the player is running now (health answers and it is in front)
     * @param playbackMs    how long it has been running without a break, as far as the launcher saw
     */
    public static Verdict check(boolean playerRunning, long playbackMs, boolean rebootPending) {
        if (rebootPending) {
            return new Verdict(Kind.REFUSED, "a reboot is already waiting for its result");
        }
        if (playerRunning && playbackMs < MIN_PLAYBACK_MS) {
            return new Verdict(Kind.REFUSED, "the player has been running for " + (playbackMs / 1000)
                    + " s, at least " + (MIN_PLAYBACK_MS / 1000) + " s are needed between reboots");
        }
        return new Verdict(Kind.GO, "");
    }
}
