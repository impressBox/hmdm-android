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
 * Decides what ADB should look like for the launcher setting "adb_mode" (PLAN D3). Pure Java, no Android
 * imports, so it is covered by JVM unit tests. AdbKeeper applies the decision and logs it.
 *
 * keep       today's behaviour: ADB on, DISALLOW_DEBUGGING_FEATURES cleared. Default; also used for an absent
 *            or unknown value, so a typo in the server can never close ADB by accident.
 * off        ADB closed, DISALLOW_DEBUGGING_FEATURES applied (again on every check).
 * on_demand  ADB closed, restriction applied, unless an open session with an expiry in the future exists.
 *            The session itself (adbSession command, P3.4) is an input: sessionExpiresAtMs. Right after boot
 *            any session is ignored, so ADB is closed at every boot. (The launcher keeps the session on disk and
 *            judges it against the boot itself, see adb/AdbSessionManager.restore; atBoot is the safe default for a
 *            check that runs before that.)
 *            Dead-man rule (PLAN D3, setting adb_deadman): while HMDM has been silent for 6 hours ADB is open, also at boot.
 */
public final class AdbPolicy {

    public static final String SETTING_MODE = "adb_mode";

    /** Prefix of every log line about ADB mode changes. Keep it stable: P1.2/P1.3 turn it into an event. */
    public static final String LOG_PREFIX = "adb_mode";

    public enum Mode {
        KEEP("keep"), ON_DEMAND("on_demand"), OFF("off");

        public final String value;

        Mode(String value) {
            this.value = value;
        }
    }

    /** What ADB should be right now. */
    public static final class Decision {
        public final Mode mode;
        /** true: ADB must be on; false: ADB must be off. */
        public final boolean adbOpen;
        /** true: DISALLOW_DEBUGGING_FEATURES must be set; false: it must be cleared. */
        public final boolean restrictDebugging;
        /** Short stable reason, for the log line. */
        public final String reason;

        Decision(Mode mode, boolean adbOpen, String reason) {
            this.mode = mode;
            this.adbOpen = adbOpen;
            this.restrictDebugging = !adbOpen && mode != Mode.KEEP;
            this.reason = reason;
        }

        /** Stable key of the state, to log only when it changes. */
        public String stateKey() {
            return mode.value + "/" + (adbOpen ? "open" : "closed") + "/" + reason;
        }
    }

    private AdbPolicy() {}

    /** Absent, empty or unknown value gives KEEP. Case and surrounding spaces are ignored. */
    public static Mode parseMode(String setting) {
        if (setting == null) {
            return Mode.KEEP;
        }
        String s = setting.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.equals("off")) {
            return Mode.OFF;
        }
        if (s.equals("on_demand")) {
            return Mode.ON_DEMAND;
        }
        return Mode.KEEP;
    }

    /**
     * @param setting             raw value of the launcher setting adb_mode, may be null
     * @param sessionExpiresAtMs  expiry (epoch ms) of an open ADB session, 0 or negative if there is none
     * @param nowMs               current time (epoch ms)
     * @param atBoot              true on the first check after the device (or launcher) started
     */
    public static Decision decide(String setting, long sessionExpiresAtMs, long nowMs, boolean atBoot) {
        return decide(setting, sessionExpiresAtMs, nowMs, atBoot, false);
    }

    /** As above; {@code deadMan} (HMDM silent for 6 hours, rule switched on) opens ADB in on_demand, also at boot. */
    public static Decision decide(String setting, long sessionExpiresAtMs, long nowMs, boolean atBoot,
                                  boolean deadMan) {
        return decide(setting, sessionExpiresAtMs, nowMs, atBoot, deadMan, false);
    }

    /**
     * As above; {@code netguardNeedsAdb} (an Ethernet change through the shell route has a restore record on disk) keeps
     * ADB open in off and on_demand, also at boot, until the record is gone.
     */
    public static Decision decide(String setting, long sessionExpiresAtMs, long nowMs, boolean atBoot,
                                  boolean deadMan, boolean netguardNeedsAdb) {
        Mode mode = parseMode(setting);
        if (netguardNeedsAdb && mode != Mode.KEEP) {
            return new Decision(mode, true, "netguard");
        }
        switch (mode) {
            case OFF:
                return new Decision(mode, false, "off");
            case ON_DEMAND:
                if (deadMan) {
                    return new Decision(mode, true, "deadman");
                }
                if (atBoot) {
                    return new Decision(mode, false, "boot");
                }
                if (sessionExpiresAtMs <= 0) {
                    return new Decision(mode, false, "no_session");
                }
                if (sessionExpiresAtMs > nowMs) {
                    return new Decision(mode, true, "session");
                }
                return new Decision(mode, false, "session_expired");
            case KEEP:
            default:
                return new Decision(Mode.KEEP, true, "keep");
        }
    }

    /** The one place that builds the log text: "adb_mode mode=off adb=closed reason=off restriction=on [detail]". */
    public static String formatEvent(Decision d, String detail) {
        StringBuilder sb = new StringBuilder(LOG_PREFIX)
                .append(" mode=").append(d.mode.value)
                .append(" adb=").append(d.adbOpen ? "open" : "closed")
                .append(" reason=").append(d.reason)
                .append(" restriction=").append(d.restrictDebugging ? "on" : "off");
        if (detail != null && !detail.trim().isEmpty()) {
            sb.append(' ').append(detail.trim());
        }
        return sb.toString();
    }
}
