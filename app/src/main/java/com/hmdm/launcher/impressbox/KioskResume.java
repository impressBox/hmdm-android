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
 * - The launcher is brought to front once per resume, so nothing that keeps covering it can cause a loop.
 * - Android sets the lock task state after startLockTask() has returned, so one look right away is not enough:
 *   it is looked at CHECKS times, CHECK_INTERVAL_MS apart, before the resume counts as failed.
 * - Leaving kiosk mode cancels whatever is pending.
 */
public final class KioskResume {

    public static final long CHECK_INTERVAL_MS = 500;
    static final int CHECKS = 10;
    /** How long the launcher may take to come to front before the resume counts as failed */
    public static final long FRONT_TIMEOUT_MS = 10_000;

    public enum Request {
        /** The launcher is in front: start the lock task now, then check() */
        PROCEED,
        /** Bring the launcher to front; the resume continues from waitingReason() */
        BRING_TO_FRONT,
        /** The launcher was already asked to come to front */
        WAIT
    }

    public enum Check { RESUMED, CHECK_AGAIN, FAILED, NOTHING_PENDING }

    private String waiting;
    private String checking;
    private int checksLeft;

    public Request request(String reason, boolean launcherInFront) {
        checking = null;
        if (launcherInFront) {
            waiting = null;
            checking = reason;
            checksLeft = CHECKS;
            return Request.PROCEED;
        }
        boolean first = waiting == null;
        waiting = reason;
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
    public Check check(boolean lockTaskRunning) {
        if (checking == null) {
            return Check.NOTHING_PENDING;
        }
        if (lockTaskRunning) {
            checking = null;
            return Check.RESUMED;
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
    }
}
