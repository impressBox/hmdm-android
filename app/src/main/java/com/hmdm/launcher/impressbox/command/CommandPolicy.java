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

package com.hmdm.launcher.impressbox.command;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The one table of what a command needs and how often it may run: the "commands" part of
 * docs/launcher-remote-commands.json (level, minSdk, callers, limit). CommandPolicyTest compares it with the JSON, so
 * a limit is changed in the contract first and here second, and nowhere else.
 */
public final class CommandPolicy {

    /** What a command needs. L0 = device owner, L1 = pm-granted permissions, L2 = shell UID, L3 = root. */
    public enum Level {
        NONE, L0, L1, L2, L3
    }

    public static final class Entry {
        public final String name;
        public final Level level;
        public final int minSdk;
        public final boolean push;
        public final boolean localApi;
        public final int max;
        public final long perSeconds;
        /** Least seconds between two runs, 0 = no rule. */
        public final long minIntervalSeconds;
        /** True for commands that only read: their events stay in logcat when they succeed. */
        public final boolean readOnly;

        Entry(String name, Level level, int minSdk, boolean push, boolean localApi, int max, long perSeconds,
              long minIntervalSeconds, boolean readOnly) {
            this.name = name;
            this.level = level;
            this.minSdk = minSdk;
            this.push = push;
            this.localApi = localApi;
            this.max = max;
            this.perSeconds = perSeconds;
            this.minIntervalSeconds = minIntervalSeconds;
            this.readOnly = readOnly;
        }
    }

    private static final long HOUR = 3600;
    private static final long DAY = 86400;
    private static final Map<String, Entry> TABLE = new LinkedHashMap<>();

    static {
        add("getCapabilities", Level.NONE, 26, true, true, 30, HOUR, 0, true);
        add("getStatus", Level.NONE, 26, true, true, 60, HOUR, 0, true);
        add("reboot", Level.L0, 26, true, true, 3, DAY, 0, false);
        add("startPlayer", Level.L0, 26, true, false, 12, HOUR, 0, false);
        add("restartPlayer", Level.L0, 26, true, false, 6, HOUR, 120, false);
        add("adbSession", Level.L0, 26, true, false, 6, HOUR, 0, false);
        add("collectDiag", Level.NONE, 26, true, false, 6, HOUR, 0, false);
        add("exec", Level.L2, 26, true, false, 30, HOUR, 0, false);
        add("setSetting", Level.L0, 26, true, false, 30, HOUR, 0, false);
        add("setAutoTime", Level.L0, 26, true, true, 12, HOUR, 0, false);
        add("setTime", Level.L0, 28, true, true, 12, HOUR, 0, false);
        add("setTimeZone", Level.L0, 28, true, true, 12, HOUR, 0, false);
        // Local API only (P5.2): the player reports its deviceId on start and when it changes; the caller check is the signature
        add("setDeviceId", Level.NONE, 26, false, true, 30, HOUR, 0, false);
        add("setSystemUpdatePolicy", Level.L0, 26, true, true, 12, HOUR, 0, false);
        add("wifiAdd", Level.L0, 26, true, false, 6, HOUR, 0, false);
        add("setProxy", Level.L0, 26, true, false, 6, HOUR, 0, false);
        add("setPrivateDns", Level.L0, 29, true, false, 6, HOUR, 0, false);
        // P4.3d: shell UID on Android 8-10, root elsewhere (or a vendor adapter); offered only on classes proven in the lab
        add("ethernetSet", Level.L2, 26, true, false, 6, HOUR, 0, false);
    }

    private CommandPolicy() {
    }

    private static void add(String name, Level level, int minSdk, boolean push, boolean localApi, int max,
                            long perSeconds, long minInterval, boolean readOnly) {
        TABLE.put(name, new Entry(name, level, minSdk, push, localApi, max, perSeconds, minInterval, readOnly));
    }

    /**
     * True when this run does not use the limit of its command: closing an ADB session ({@code adbSession} with
     * {@code minutes} 0) must always be possible, however many sessions were opened this hour. Contract: "limit.exemptWhen".
     */
    public static boolean limitExempt(String cmd, com.fasterxml.jackson.databind.JsonNode args) {
        return limitExempt(cmd, args, CallerType.PUSH);
    }

    /**
     * As above, and {@code getStatus} from the local API: the player polls it and a read-only answer must not run into
     * the hourly limit meant for the signed path. Contract: "limit.exemptWhen" of getStatus.
     */
    public static boolean limitExempt(String cmd, com.fasterxml.jackson.databind.JsonNode args, CallerType caller) {
        if ("getStatus".equals(cmd) && caller == CallerType.LOCAL_API) {
            return true;
        }
        return "adbSession".equals(cmd) && args != null && args.path("minutes").isInt()
                && args.path("minutes").asInt(-1) == 0;
    }

    /** impressBox P6.1: the only commands the launcher's first-aid reflexes may run (PLAN D6: no reboot, nothing else). */
    public static boolean firstAidAllowed(String cmd) {
        return "startPlayer".equals(cmd) || "restartPlayer".equals(cmd);
    }

    /** The entry of a command, null when the name is not a command. */
    public static Entry get(String cmd) {
        return cmd == null ? null : TABLE.get(cmd);
    }

    public static Map<String, Entry> all() {
        return Collections.unmodifiableMap(TABLE);
    }
}
