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

/**
 * The steps of one kiosk resume (pure Java, JVM-tested; MainActivity is the glue, main thread only):
 * wait for the launcher to be in front, start the lock task, then look until it is really running.
 *
 * MainActivity keeps one instance for the whole process, because Android may recreate the activity at any time:
 * the new activity asks what is pending (timerDelayMs, frontDelayMs, isChecking) and schedules it again. Times are
 * elapsedRealtime() milliseconds given by the caller.
 *
 * - The launcher is brought to front once per resume, so nothing that keeps covering it can cause a loop.
 * - Android sets the lock task state after startLockTask() has returned, so one look right away is not enough:
 *   it is looked at CHECKS times, CHECK_INTERVAL_MS apart, before the resume counts as failed.
 * - It has not failed when nothing can lock right now (Blocker): kiosk mode then stays on for the normal flow.
 * - A failed resume is always retried, also when the exit was "until restart".
 * - Leaving kiosk mode cancels whatever is pending.
 */
public final class KioskResume {

    public static final long CHECK_INTERVAL_MS = 500;
    static final int CHECKS = 30;
    /** How long the launcher may take to come to front before the resume counts as failed */
    public static final long FRONT_TIMEOUT_MS = 10_000;
    /** Wait before a failed resume is tried again when kiosk_exit_minutes is 0 */
    static final long FAILED_RETRY_MINUTES = 5;
    /** How long after the suspension timer the process-wide wake-up looks whether an activity handled it */
    public static final long WAKE_UP_AFTER_MS = 30_000;

    public enum Request {
        /** The launcher is in front: start the lock task now, then check() */
        PROCEED,
        /** Bring the launcher to front; the resume continues from waitingReason() */
        BRING_TO_FRONT,
        /** The launcher was already asked to come to front */
        WAIT
    }

    public enum Check { RESUMED, BLOCKED, NOT_WANTED, CHECK_AGAIN, FAILED, NOTHING_PENDING }

    /** Why the lock task cannot start now although nothing is wrong */
    public enum Blocker { NONE, SERVER_LOCK, APP_MISSING }

    private String waiting;
    private String checking;
    private int checksLeft;
    private String reason;
    // Deadlines; -1 = none
    private long timerAt = -1;
    private long frontBy = -1;

    public static Blocker blocker(boolean serverLock, boolean kioskAppInstalled) {
        if (serverLock) {
            return Blocker.SERVER_LOCK;
        }
        return kioskAppInstalled ? Blocker.NONE : Blocker.APP_MISSING;
    }

    /**
     * Is there a kiosk to go back to? Yes when the configuration is the one the exit switched off, or has kiosk
     * mode on (a newer one from the server).
     */
    public static boolean kioskWanted(boolean haveConfig, boolean switchedOffByExit, boolean kioskModeOn) {
        return haveConfig && (switchedOffByExit || kioskModeOn);
    }

    /**
     * For the process-wide wake-up: true when the suspension timer is overdue (no activity handled it, or it
     * would have been cleared) and there is a kiosk to go back to.
     */
    public boolean needsWakeUp(long nowMs, boolean kioskWanted) {
        return kioskWanted && timerDelayMs(nowMs) == 0;
    }

    /** How long kiosk mode stays off after a failed resume; minutes is the kiosk_exit_minutes setting. */
    public static long retryMinutes(long minutes) {
        return minutes > 0 ? minutes : FAILED_RETRY_MINUTES;
    }

    /** The suspension ends by itself at this time. */
    public void setTimer(long atMs) {
        timerAt = atMs;
    }

    /** Time left until the suspension timer, 0 when overdue, -1 when there is none. */
    public long timerDelayMs(long nowMs) {
        return timerAt < 0 ? -1 : Math.max(0, timerAt - nowMs);
    }

    /** Time left for the launcher to come to front, 0 when overdue, -1 when no resume waits for it. */
    public long frontDelayMs(long nowMs) {
        return waiting == null ? -1 : Math.max(0, frontBy - nowMs);
    }

    /** True while the lock task started by a resume is still being looked for. */
    public boolean isChecking() {
        return checking != null;
    }

    /** The reason of the latest request, for the server log. */
    public String reason() {
        return reason;
    }

    /** A resume starts; it replaces the suspension timer. */
    public Request request(String reason, boolean launcherInFront, long nowMs) {
        this.reason = reason;
        timerAt = -1;
        checking = null;
        if (launcherInFront) {
            waiting = null;
            checking = reason;
            checksLeft = CHECKS;
            return Request.PROCEED;
        }
        boolean first = waiting == null;
        waiting = reason;
        if (first) {
            frontBy = nowMs + FRONT_TIMEOUT_MS;
        }
        return first ? Request.BRING_TO_FRONT : Request.WAIT;
    }

    /** The reason of the resume waiting for the launcher to come to front, or null. */
    public String waitingReason() {
        return waiting;
    }

    /** The launcher did not come to front in time: the reason of the resume given up, or null if none waited. */
    public String giveUpWaiting() {
        String reason = waiting;
        waiting = null;
        return reason;
    }

    /** One look at the lock task after PROCEED. */
    public Check check(boolean kioskWanted, boolean lockTaskRunning, Blocker blocker) {
        if (checking == null) {
            return Check.NOTHING_PENDING;
        }
        if (!kioskWanted) {
            checking = null;
            return Check.NOT_WANTED;
        }
        if (lockTaskRunning) {
            checking = null;
            return Check.RESUMED;
        }
        if (blocker != Blocker.NONE) {
            checking = null;
            return Check.BLOCKED;
        }
        if (--checksLeft > 0) {
            return Check.CHECK_AGAIN;
        }
        checking = null;
        return Check.FAILED;
    }

    /** Kiosk mode is being left: forget the pending resume. */
    public void cancel() {
        waiting = null;
        checking = null;
        timerAt = -1;
    }
}
