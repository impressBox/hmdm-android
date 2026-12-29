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
 * Which kiosk exit codes may be used (pure Java, JVM-tested): 4 to 16 digits. Anything else is treated as off by
 * KioskExitCode, which writes the reason (never the code) to the server log.
 */
public final class KioskExitCodeRule {

    public static final int MIN_LENGTH = 4;
    public static final int MAX_LENGTH = 16;

    private KioskExitCodeRule() {}

    /** The code with surrounding spaces removed; null when there is none (null, empty or "off"). */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String code = raw.trim();
        if (code.isEmpty() || "off".equalsIgnoreCase(code)) {
            return null;
        }
        return code;
    }

    /**
     * Null when the code can be used, otherwise why not. The reason goes to the server log, so it never
     * contains the code itself.
     */
    public static String problem(String code) {
        if (code == null || code.isEmpty()) {
            return "no code";
        }
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c < '0' || c > '9') {
                return "not digits only";
            }
        }
        if (code.length() < MIN_LENGTH) {
            return "shorter than " + MIN_LENGTH + " digits";
        }
        if (code.length() > MAX_LENGTH) {
            return "longer than " + MAX_LENGTH + " digits";
        }
        return null;
    }
}
