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

import java.util.regex.Pattern;

/**
 * The hardware serial of this device, the identity a signed command is bound to next to the HMDM number (which the
 * server can change). Pure rules; the Android reading is {@link AndroidDeviceSerial}.
 */
public interface DeviceSerial {

    /** The serial of this device, or null when it cannot be read ("no serial": the number check alone applies). */
    String serial();

    /** Format of the {@code sn} field of an envelope: printable ASCII without spaces, 1-64 characters. */
    Pattern ENVELOPE_SN = Pattern.compile("[\\x21-\\x7E]{1,64}");

    /** A serial of the device as a comparable value: null for null, blank or the placeholder {@code unknown}. */
    static String clean(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty() || "unknown".equalsIgnoreCase(s)) {
            return null;
        }
        return s;
    }

    /**
     * The first usable serial of the candidates, tried in order; a candidate that throws counts as "no serial". The
     * same chain serves what the launcher reports to HMDM and what the verifier binds commands to.
     */
    static String firstUsable(java.util.List<java.util.function.Supplier<String>> candidates) {
        for (java.util.function.Supplier<String> c : candidates) {
            try {
                String s = clean(c.get());
                if (s != null) {
                    return s;
                }
            } catch (RuntimeException e) { // includes SecurityException
                // next candidate
            }
        }
        return null;
    }

    /** Both sides compared the way the signer writes them: case does not matter. */
    static boolean same(String a, String b) {
        return a != null && b != null && a.equalsIgnoreCase(b);
    }
}
