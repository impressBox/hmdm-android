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

import java.util.List;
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

    /**
     * True when the tables show an ESTABLISHED connection to one of the adbd ports that does not belong to the
     * launcher. Two kinds of line count:
     * <ul>
     *   <li>the client end (remote port is an adbd port): its owner uid is the app that connected; foreign when the
     *       uid is not {@code launcherUid};</li>
     *   <li>the adbd end (local port is an adbd port): its owner is adbd, so the peer decides: foreign when the
     *       remote address is not loopback (a LAN or VPN peer). A loopback peer is judged by its client-end line.</li>
     * </ul>
     * Unreadable (null) tables are skipped. Where the app may not read /proc/net/tcp the tables are empty and the
     * answer is false; the caller treats that as "no foreign session seen", never as proof of none.
     */
    public static boolean foreignSession(int launcherUid, List<Integer> adbPorts, String... tables) {
        // first pass: the launcher's own client ends, as "address:port" of their local side
        java.util.Set<String> own = new java.util.HashSet<>();
        for (String table : tables) {
            for (String[] f : established(table)) {
                if (adbPorts.contains(portOf(f[2])) && parseUid(f[7]) == launcherUid) {
                    own.add(f[1].toUpperCase(Locale.ROOT));
                }
            }
        }
        for (String table : tables) {
            for (String[] f : established(table)) {
                if (adbPorts.contains(portOf(f[2]))) {
                    if (parseUid(f[7]) != launcherUid) {
                        return true;
                    }
                } else if (adbPorts.contains(portOf(f[1])) && !loopback(f[2])
                        && !own.contains(f[2].toUpperCase(Locale.ROOT))) {
                    // the adbd end of a connection that is not one of the launcher's own (the launcher also
                    // connects to its own LAN address when it measures the exposure)
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The adbd listening ports that can be told from the tables: LISTEN sockets bound to every interface (0.0.0.0 or ::)
     * whose owner is the shell user (2000) or root (0), the two users adbd runs as. Null tables are skipped, so an
     * unreadable table gives an empty list, never a guess. Another root daemon that listens on all interfaces is counted
     * too: the caller treats the result as "adbd may listen here".
     */
    public static List<Integer> adbdListenPorts(String... tables) {
        List<Integer> ports = new java.util.ArrayList<>();
        if (tables == null) {
            return ports;
        }
        for (String table : tables) {
            if (table == null) {
                continue;
            }
            for (String line : table.split("\n")) {
                String[] f = line.trim().split("\\s+");
                if (f.length < 8 || !f[0].endsWith(":") || !f[3].equals("0A")) {
                    continue;
                }
                int uid = parseUid(f[7]);
                if ((uid != 0 && uid != 2000) || !wildcard(f[1])) {
                    continue;
                }
                int port = portOf(f[1]);
                if (port > 0 && !ports.contains(port)) {
                    ports.add(port);
                }
            }
        }
        return ports;
    }

    /** The adbd listening ports of {@link #adbdListenPorts} that are not in {@code covered} (the jumps' ports and the canaries). */
    public static List<Integer> uncoveredAdbdPorts(List<Integer> covered, String... tables) {
        List<Integer> out = new java.util.ArrayList<>();
        for (int p : adbdListenPorts(tables)) {
            if (!covered.contains(p)) {
                out.add(p);
            }
        }
        return out;
    }

    private static boolean wildcard(String entry) {
        int colon = entry.lastIndexOf(':');
        String a = colon < 0 ? entry : entry.substring(0, colon);
        for (int i = 0; i < a.length(); i++) {
            if (a.charAt(i) != '0') {
                return false;
            }
        }
        return a.length() == 8 || a.length() == 32;
    }

    private static List<String[]> established(String table) {
        List<String[]> out = new java.util.ArrayList<>();
        if (table == null) {
            return out;
        }
        for (String line : table.split("\n")) {
            String[] f = line.trim().split("\\s+");
            if (f.length >= 8 && f[0].endsWith(":") && f[3].equals("01")) {
                out.add(f);
            }
        }
        return out;
    }

    private static int portOf(String addr) {
        int colon = addr.lastIndexOf(':');
        if (colon < 0) {
            return -1;
        }
        try {
            return Integer.parseInt(addr.substring(colon + 1), 16);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int parseUid(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** The address part of a table entry (hex, host order words) is loopback: 127.0.0.0/8, ::1 or ::ffff:127.x. */
    static boolean loopback(String entry) {
        int colon = entry.lastIndexOf(':');
        String a = (colon < 0 ? entry : entry.substring(0, colon)).toUpperCase(Locale.ROOT);
        if (a.length() == 8) {
            return a.endsWith("7F"); // little-endian word: the first octet is the last byte
        }
        if (a.length() == 32) {
            if (a.equals("00000000000000000000000001000000")) {
                return true;
            }
            return a.startsWith("0000000000000000FFFF0000") && a.endsWith("7F");
        }
        return false;
    }
}
