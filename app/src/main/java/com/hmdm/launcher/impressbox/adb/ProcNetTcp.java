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

import java.util.Locale;

/** Reads the text of /proc/net/tcp and /proc/net/tcp6 to find a listening port (state 0A). Pure Java. */
public final class ProcNetTcp {

    /** The classic ADB TCP port 5555 is 0x15B3. */
    public static final int ADB_PORT = 5555;

    private ProcNetTcp() {
    }

    /** True when some line of the table is a LISTEN socket on {@code port}. Null tables (unreadable) are skipped. */
    public static boolean listening(int port, String... tables) {
        String hex = String.format(Locale.ROOT, "%04X", port);
        for (String table : tables) {
            if (table == null) {
                continue;
            }
            for (String line : table.split("\n")) {
                String[] f = line.trim().split("\\s+");
                if (f.length < 4 || !f[0].endsWith(":")) {
                    continue; // header or damaged line
                }
                int colon = f[1].lastIndexOf(':');
                if (colon < 0) {
                    continue;
                }
                if (f[1].substring(colon + 1).equalsIgnoreCase(hex) && f[3].equals("0A")) {
                    return true;
                }
            }
        }
        return false;
    }
}
