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

package com.hmdm.launcher.impressbox.vpn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Rules for the WireGuard AllowedIPs list (impressBox review M6). Pure Java, no Android types.
 *
 * The list decides which destinations go into the tunnel. A default route, or a range that covers the MDM or
 * log server, would pull that traffic into the tunnel and could cut the device off from the server that
 * fixes it. So a list is refused when it holds a default route, a prefix shorter than {@link #MIN_PREFIX_V4}
 * (IPv4) or {@link #MIN_PREFIX_V6} (IPv6), an entry that does not parse, or a range containing one of the
 * protected addresses (the caller resolves the MDM and log server names and passes the raw address bytes).
 */
public final class VpnAllowedIps {

    public static final int MIN_PREFIX_V4 = 16;
    public static final int MIN_PREFIX_V6 = 48;
    public static final int MAX_ENTRIES = 32;

    private VpnAllowedIps() {
    }

    /** Outcome of {@link #check}: either the normalised list or the reason it was refused. */
    public static final class Result {
        /** Comma-separated list to put in the config; null when refused. */
        public final String value;
        /** Why the list was refused; null when accepted. */
        public final String problem;

        private Result(String value, String problem) {
            this.value = value;
            this.problem = problem;
        }

        public boolean ok() {
            return problem == null;
        }
    }

    /** What the keeper writes into the config: the routes to use and, when they are not the wanted ones, why. */
    public static final class Decision {
        public final String routes;
        /** Null when the wanted list is used (or it is the build default itself). */
        public final String problem;

        private Decision(String routes, String problem) {
            this.routes = routes;
            this.problem = problem;
        }
    }

    /**
     * The routes to use. A list equal to the build default is taken as it is. Any other list is used only when it was
     * checked against every protected address, so when one of the protected names did not resolve nothing can be
     * compared and the build default is used instead (fail closed), with a problem text for the status line.
     *
     * @param unresolvedNames  protected server names that did not resolve (empty or null: all did)
     */
    public static Decision decide(String routes, String buildDefault, Collection<byte[]> protectedAddresses,
                                  Collection<String> unresolvedNames) {
        if (routes != null && routes.trim().equals(buildDefault == null ? "" : buildDefault.trim())) {
            return new Decision(routes, null);
        }
        if (unresolvedNames != null && !unresolvedNames.isEmpty()) {
            StringBuilder names = new StringBuilder();
            for (String n : unresolvedNames) {
                if (names.length() > 0) {
                    names.append(", ");
                }
                names.append(shorten(n));
            }
            return new Decision(buildDefault, "AllowedIPs not checked (cannot resolve " + names
                    + "), using the build default");
        }
        Result checked = check(routes, protectedAddresses);
        if (!checked.ok()) {
            return new Decision(buildDefault, "AllowedIPs refused (" + checked.problem + "), using the build default");
        }
        return new Decision(routes, null);
    }

    /**
     * @param raw       the list as given (commas and/or white space between entries)
     * @param protectedAddresses  4-byte (IPv4) or 16-byte (IPv6) addresses that must stay outside the tunnel
     */
    public static Result check(String raw, Collection<byte[]> protectedAddresses) {
        if (raw == null || raw.trim().isEmpty()) {
            return refuse("empty list");
        }
        String[] parts = raw.trim().split("[,\\s]+");
        if (parts.length > MAX_ENTRIES) {
            return refuse("more than " + MAX_ENTRIES + " entries");
        }
        List<byte[]> addresses = new ArrayList<>();
        List<Integer> prefixes = new ArrayList<>();
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            String text = part;
            int slash = part.indexOf('/');
            byte[] address;
            int prefix;
            if (slash < 0) {
                address = parseAddress(part);
                if (address == null) {
                    return refuse("not an address: " + shorten(part));
                }
                prefix = address.length * 8;
            } else {
                address = parseAddress(part.substring(0, slash));
                if (address == null) {
                    return refuse("not an address: " + shorten(part));
                }
                prefix = parsePrefix(part.substring(slash + 1), address.length * 8);
                if (prefix < 0) {
                    return refuse("bad prefix length: " + shorten(part));
                }
            }
            if (prefix == 0) {
                return refuse("default route: " + shorten(part));
            }
            int min = address.length == 4 ? MIN_PREFIX_V4 : MIN_PREFIX_V6;
            if (prefix < min) {
                return refuse("prefix shorter than /" + min + ": " + shorten(part));
            }
            addresses.add(address);
            prefixes.add(prefix);
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(text);
        }
        if (addresses.isEmpty()) {
            return refuse("empty list");
        }
        if (protectedAddresses != null) {
            for (byte[] guarded : protectedAddresses) {
                if (guarded == null) {
                    continue;
                }
                for (int i = 0; i < addresses.size(); i++) {
                    if (covers(addresses.get(i), prefixes.get(i), guarded)) {
                        return refuse("a range covers the server address " + format(guarded));
                    }
                }
            }
        }
        return new Result(out.toString(), null);
    }

    /** True when the network address/prefix contains the address (same family only). */
    static boolean covers(byte[] network, int prefix, byte[] address) {
        if (network.length != address.length) {
            return false;
        }
        int full = prefix / 8;
        for (int i = 0; i < full; i++) {
            if (network[i] != address[i]) {
                return false;
            }
        }
        int rest = prefix % 8;
        if (rest == 0) {
            return true;
        }
        int mask = (0xFF << (8 - rest)) & 0xFF;
        return (network[full] & mask) == (address[full] & mask);
    }

    private static Result refuse(String why) {
        return new Result(null, why);
    }

    private static String shorten(String s) {
        return s.length() > 60 ? s.substring(0, 60) + "..." : s;
    }

    private static int parsePrefix(String s, int max) {
        if (s.isEmpty() || s.length() > 3) {
            return -1;
        }
        int v = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            v = v * 10 + (c - '0');
        }
        return v > max ? -1 : v;
    }

    /** IPv4 dotted quad or IPv6 text (with "::" and an optional dotted tail); null when it is neither. */
    static byte[] parseAddress(String s) {
        if (s.indexOf(':') >= 0) {
            return parseV6(s);
        }
        return parseV4(s);
    }

    private static byte[] parseV4(String s) {
        String[] octets = s.split("\\.", -1);
        if (octets.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String o = octets[i];
            if (o.isEmpty() || o.length() > 3) {
                return null;
            }
            int v = 0;
            for (int j = 0; j < o.length(); j++) {
                char c = o.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                v = v * 10 + (c - '0');
            }
            if (v > 255) {
                return null;
            }
            out[i] = (byte) v;
        }
        return out;
    }

    private static byte[] parseV6(String s) {
        if (s.indexOf('%') >= 0 || s.isEmpty()) {
            return null;
        }
        int dbl = s.indexOf("::");
        if (dbl >= 0 && s.indexOf("::", dbl + 1) >= 0) {
            return null;
        }
        String head = dbl >= 0 ? s.substring(0, dbl) : s;
        String tail = dbl >= 0 ? s.substring(dbl + 2) : "";
        List<Integer> a = new ArrayList<>();
        List<Integer> b = new ArrayList<>();
        if (!groups(head, a, dbl < 0)) {
            return null;
        }
        if (dbl >= 0 && !groups(tail, b, true)) {
            return null;
        }
        int total = a.size() + b.size();
        if (dbl < 0 ? total != 8 : total > 7) {
            return null;
        }
        int[] g = new int[8];
        for (int i = 0; i < a.size(); i++) {
            g[i] = a.get(i);
        }
        for (int i = 0; i < b.size(); i++) {
            g[8 - b.size() + i] = b.get(i);
        }
        byte[] out = new byte[16];
        for (int i = 0; i < 8; i++) {
            out[2 * i] = (byte) (g[i] >> 8);
            out[2 * i + 1] = (byte) g[i];
        }
        return out;
    }

    /** Hex groups separated by ':'; a dotted IPv4 tail counts as two groups when allowed (last position). */
    private static boolean groups(String text, List<Integer> out, boolean tailMayBeV4) {
        if (text.isEmpty()) {
            return true;
        }
        String[] parts = text.split(":", -1);
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.indexOf('.') >= 0) {
                if (i != parts.length - 1 || !tailMayBeV4) {
                    return false;
                }
                byte[] v4 = parseV4(p);
                if (v4 == null) {
                    return false;
                }
                out.add(((v4[0] & 0xFF) << 8) | (v4[1] & 0xFF));
                out.add(((v4[2] & 0xFF) << 8) | (v4[3] & 0xFF));
                continue;
            }
            if (p.isEmpty() || p.length() > 4) {
                return false;
            }
            int v = 0;
            for (int j = 0; j < p.length(); j++) {
                int d = Character.digit(p.charAt(j), 16);
                if (d < 0) {
                    return false;
                }
                v = v * 16 + d;
            }
            out.add(v);
        }
        return true;
    }

    private static String format(byte[] address) {
        StringBuilder sb = new StringBuilder();
        if (address.length == 4) {
            for (int i = 0; i < 4; i++) {
                if (i > 0) {
                    sb.append('.');
                }
                sb.append(address[i] & 0xFF);
            }
        } else {
            for (int i = 0; i < address.length; i += 2) {
                if (i > 0) {
                    sb.append(':');
                }
                sb.append(String.format(Locale.US, "%x", ((address[i] & 0xFF) << 8) | (address[i + 1] & 0xFF)));
            }
        }
        return sb.toString();
    }
}
