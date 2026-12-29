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
package com.hmdm.launcher.impressbox.events;

/** Which lines of RemoteLogger go to the log server (docs/launcher-events.json, "plainLines"). Pure Java. */
public final class ElkFilter {
    // Same numbers as Const.LOG_*; copied so this class and its tests need no Android classes
    public static final int ERROR = 1;
    public static final int WARN = 2;
    public static final int INFO = 3;
    public static final int DEBUG = 4;
    public static final int VERBOSE = 5;

    private static final String IMPRESSBOX_PACKAGE = "com.hmdm.launcher.impressbox.";

    private ElkFilter() {
    }

    /** True when the answer depends on who wrote the line (only INFO does), so the caller must be looked up. */
    public static boolean needsCaller(int level) {
        return level == INFO;
    }

    /**
     * impressBox code: INFO and above. Upstream code: WARN and above. DEBUG and VERBOSE: both, only while elk_debug
     * is on.
     */
    public static boolean accept(int level, boolean fromImpressbox, boolean debugOn) {
        if (level <= WARN) {
            return true;
        }
        if (level == INFO) {
            return fromImpressbox;
        }
        return debugOn;
    }

    public static boolean isImpressboxClass(String className) {
        return className != null && className.startsWith(IMPRESSBOX_PACKAGE);
    }

    /** The document severity of a RemoteLogger level. */
    public static String severity(int level) {
        switch (level) {
            case ERROR:
                return EventDocuments.SEVERITY_ERROR;
            case WARN:
                return EventDocuments.SEVERITY_WARN;
            case INFO:
                return EventDocuments.SEVERITY_INFO;
            default:
                return EventDocuments.SEVERITY_DEBUG;
        }
    }

    /** Value of the launcher settings elk_enabled / elk_debug: null (not set) gives the default. */
    public static boolean setting(String value, boolean defaultValue) {
        if (value == null || value.trim().isEmpty()) {
            return defaultValue;
        }
        String v = value.trim();
        if ("false".equalsIgnoreCase(v) || "0".equals(v) || "off".equalsIgnoreCase(v) || "no".equalsIgnoreCase(v)) {
            return false;
        }
        if ("true".equalsIgnoreCase(v) || "1".equals(v) || "on".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v)) {
            return true;
        }
        return defaultValue;
    }
}
