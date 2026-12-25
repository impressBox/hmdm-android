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
 * How long the player has been in front without a break. Fed with samples (elapsed-realtime milliseconds, "is the
 * player in front or healthy"); a sample without the player ends the run. Pure: no Android classes.
 * The tracker lives in the launcher process, so after a launcher restart it knows only what it has seen since:
 * the reboot rule then errs on the side of refusing.
 */
public final class PlaybackTracker {

    private long since = -1;

    public synchronized void sample(long nowMs, boolean playerUp) {
        if (!playerUp) {
            since = -1;
        } else if (since < 0) {
            since = nowMs;
        }
    }

    /** True when the last sample saw the player up. */
    public synchronized boolean running() {
        return since >= 0;
    }

    /** Milliseconds of unbroken playback seen up to {@code nowMs}, 0 when the player is not up. */
    public synchronized long playbackMs(long nowMs) {
        return since < 0 ? 0 : Math.max(0, nowMs - since);
    }
}
