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
package com.hmdm.launcher.impressbox.guard;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Push types that apps on the device may send through the plugin service (sendPush). An allow-list: the types
 * Headwind plugins use to talk to the launcher; every other type is for the MDM server channel only and is
 * refused for a local caller. Pure Java, covered by JVM unit tests.
 *
 * <ul>
 * <li>configUpdated: ask for a configuration refresh (HeadwindMDM library client apps).</li>
 * <li>runApp: bring an app to the foreground (package other than the launcher, see {@link PushIntentRule}).</li>
 * <li>broadcast: relay a broadcast to another app (package other than the launcher).</li>
 * <li>textMessage: the message type of the Headwind messaging plugin, relayed to the plugins (com.hmdm.pager).</li>
 * </ul>
 */
public final class LocalPushRule {

    private static final Set<String> ALLOWED = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "configUpdated", "runApp", "broadcast", "textMessage")));

    /** One log line per type and minute at most, so a noisy caller cannot flood the log. */
    public static final long LOG_INTERVAL_MS = 60_000L;

    private LocalPushRule() {
    }

    public static boolean isAllowedFromLocalCaller(String type) {
        return type != null && ALLOWED.contains(type.trim());
    }

    /** The allowed types, for the contract documents. */
    public static Set<String> allowedTypes() {
        return ALLOWED;
    }

    /** Rate limiter for the "refused" log line; one instance per process. */
    public static final class RefusalLog {
        private final Map<String, Long> last = new HashMap<>();

        /** True when a refusal of this type should be logged now (and records it). */
        public synchronized boolean shouldLog(String type, long nowMs) {
            String key = type == null ? "" : (type.length() > 64 ? type.substring(0, 64) : type);
            Long prev = last.get(key);
            if (prev != null && nowMs - prev < LOG_INTERVAL_MS && nowMs >= prev) {
                return false;
            }
            if (last.size() > 64) {
                last.clear();
            }
            last.put(key, nowMs);
            return true;
        }
    }
}
