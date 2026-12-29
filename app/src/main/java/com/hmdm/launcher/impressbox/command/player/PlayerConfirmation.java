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
 * Judges "is the player back" from samples taken while waiting. Signals, in the order of strength:
 * {@code health} (the player's HealthServer on 127.0.0.1:3050 answered) and {@code foreground} (the player is in
 * front: UsageStats if granted, else process importance).
 *
 * For a restart the old process must not count. If the launcher can see process ids ({@code pid} known) a new id
 * confirms; if it cannot (a normal app does not see other apps' processes), the samples must first show the player
 * down (no health, not in front) and only a later healthy or foreground sample confirms.
 * Pure: no Android classes, time is passed in.
 */
public final class PlayerConfirmation {

    public static final int PID_UNKNOWN = -1;
    public static final int PID_NOT_RUNNING = 0;

    public enum State { WAITING, CONFIRMED, TIMED_OUT }

    private final boolean restart;
    private final int pidBefore;
    private final long deadlineMs;
    private boolean sawDown;
    private String signal;
    private int pidAfter = PID_UNKNOWN;

    /**
     * @param restart   true for restartPlayer (the old process must be gone), false for startPlayer
     * @param pidBefore process id before the action, {@link #PID_UNKNOWN} or {@link #PID_NOT_RUNNING}
     * @param startMs   time the wait began
     * @param waitMs    how long to wait
     */
    public PlayerConfirmation(boolean restart, int pidBefore, long startMs, long waitMs) {
        this.restart = restart;
        this.pidBefore = pidBefore;
        this.deadlineMs = startMs + waitMs;
    }

    public State sample(long nowMs, boolean healthy, boolean foreground, int pidNow) {
        if (signal != null) {
            return State.CONFIRMED;
        }
        pidAfter = pidNow;
        boolean up = healthy || foreground;
        if (!up) {
            sawDown = true;
        }
        if (up && newProcess(pidNow)) {
            signal = healthy ? "health" : "foreground";
            return State.CONFIRMED;
        }
        return nowMs >= deadlineMs ? State.TIMED_OUT : State.WAITING;
    }

    private boolean newProcess(int pidNow) {
        if (!restart) {
            return true;
        }
        if (pidBefore > 0 && pidNow > 0) {
            return pidNow != pidBefore;
        }
        if (pidBefore == PID_NOT_RUNNING && pidNow > 0) {
            return true;
        }
        return sawDown;
    }

    /** "health" or "foreground" once confirmed, else null. */
    public String signal() {
        return signal;
    }

    public int pidAfter() {
        return pidAfter;
    }
}
