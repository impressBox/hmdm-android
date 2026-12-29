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

import com.hmdm.launcher.impressbox.AdbPolicy;
import com.hmdm.launcher.impressbox.command.CommandCode;

/**
 * What an {@code adbSession} command should do, decided from the settings and whether a session is open. Pure Java.
 *
 * Order: minutes out of range, then a close of an open session (always allowed: ending a session is never unsafe, also
 * when the configuration switched remote_shell off meanwhile), then remote_shell off (MANAGED_BY_CONFIG), then adb_mode:
 * off is REFUSED, keep answers OK with "already permanently on", on_demand opens or closes.
 */
public final class AdbSessionPlanner {

    public enum Kind {
        /** Not a valid minutes value. */
        BAD_ARGUMENT,
        /** remote_shell is not on in the configuration. */
        MANAGED_BY_CONFIG,
        /** adb_mode is off. */
        REFUSED_OFF,
        /** adb_mode is keep: ADB is permanently on, nothing to open or close. */
        ALREADY_ON,
        /** minutes 0 and no session is open. */
        NOTHING_TO_CLOSE,
        OPEN,
        CLOSE
    }

    public static final class Plan {
        public final Kind kind;
        public final CommandCode code;
        public final String message;

        Plan(Kind kind, CommandCode code, String message) {
            this.kind = kind;
            this.code = code;
            this.message = message;
        }
    }

    public static final int MAX_MINUTES = 120;

    private AdbSessionPlanner() {
    }

    public static Plan plan(boolean remoteShellOn, AdbPolicy.Mode mode, int minutes, boolean sessionOpen) {
        if (minutes < 0 || minutes > MAX_MINUTES) {
            return new Plan(Kind.BAD_ARGUMENT, CommandCode.BAD_ARGUMENT, "minutes must be 0-" + MAX_MINUTES);
        }
        if (minutes == 0 && sessionOpen) {
            return new Plan(Kind.CLOSE, CommandCode.OK, "ADB session closed");
        }
        if (!remoteShellOn) {
            return new Plan(Kind.MANAGED_BY_CONFIG, CommandCode.MANAGED_BY_CONFIG,
                    "adbSession is switched off: the configuration has not set " + OnOffSetting.REMOTE_SHELL + " to on");
        }
        switch (mode) {
            case OFF:
                return new Plan(Kind.REFUSED_OFF, CommandCode.REFUSED,
                        "adb_mode is off: ADB stays closed and a session cannot open it");
            case KEEP:
                return new Plan(Kind.ALREADY_ON, CommandCode.OK,
                        "adb_mode is keep: ADB is already permanently on, there is no session to " + (minutes == 0 ? "close" : "open"));
            default:
                if (minutes == 0) {
                    return new Plan(Kind.NOTHING_TO_CLOSE, CommandCode.OK, "no ADB session is open");
                }
                return new Plan(Kind.OPEN, CommandCode.OK, "ADB open for " + minutes + " minutes");
        }
    }
}
