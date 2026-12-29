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
package com.hmdm.launcher.impressbox.adb.fence;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The launcher settings of the optional "restrict the adbd TCP port to loopback and the VPN" hardening, read from the
 * HMDM configuration. Pure Java.
 *
 * <ul>
 *   <li>{@code adb_firewall} = off | watch | on, default off (nothing is ever loaded or removed while it is off); any
 *       other value sets {@link #badSetting} and changes nothing</li>
 *   <li>{@code adb_root_route} = none | su | adbd_root, default none</li>
 *   <li>{@code adb_vpn_net} = IPv4 CIDR, default {@value #DEFAULT_VPN_NET}; a bad value falls back to the default</li>
 *   <li>{@code adb_deny_src} = optional comma-separated IPv4 addresses that never get in, even inside the VPN net</li>
 * </ul>
 */
public final class FenceSettings {

    public static final String SETTING_FIREWALL = "adb_firewall";
    public static final String SETTING_ROOT_ROUTE = "adb_root_route";
    public static final String SETTING_VPN_NET = "adb_vpn_net";
    public static final String SETTING_DENY_SRC = "adb_deny_src";
    public static final String DEFAULT_VPN_NET = "10.67.0.0/24";
    private static final int MAX_DENY = 4;

    public final FenceMode mode;
    public final RootRoute route;
    /** Normalized CIDR, for example 10.67.0.0/24. */
    public final String vpnNet;
    /** Dotted IPv4 addresses, at most four, possibly empty. */
    public final List<String> denySrc;
    /**
     * {@code adb_firewall} holds a value this build does not know (for example a typo). The mode then reads as off, but
     * the machine must not act on it: it keeps the applied state, removes nothing and reports {@code bad_setting}.
     */
    public final boolean badSetting;

    public FenceSettings(FenceMode mode, RootRoute route, String vpnNet, List<String> denySrc) {
        this(mode, route, vpnNet, denySrc, false);
    }

    public FenceSettings(FenceMode mode, RootRoute route, String vpnNet, List<String> denySrc, boolean badSetting) {
        this.mode = mode;
        this.route = route;
        this.vpnNet = vpnNet;
        this.denySrc = Collections.unmodifiableList(new ArrayList<>(denySrc));
        this.badSetting = badSetting;
    }

    /** Every argument may be null (setting absent). */
    public static FenceSettings parse(String firewall, String rootRoute, String vpnNet, String denySrc) {
        String net = normalizeCidr(vpnNet);
        List<String> deny = new ArrayList<>();
        if (denySrc != null) {
            for (String part : denySrc.split("[,;\\s]+")) {
                String a = normalizeAddress(part);
                if (a != null && !deny.contains(a) && deny.size() < MAX_DENY) {
                    deny.add(a);
                }
            }
        }
        return new FenceSettings(FenceMode.parse(firewall), RootRoute.parse(rootRoute),
                net != null ? net : DEFAULT_VPN_NET, deny, !FenceMode.isKnown(firewall));
    }

    /**
     * Reads the four settings from the HMDM configuration through {@code source} (setting name to the server's value,
     * null when the server did not set it). A source that throws is read as "not set", so a broken read leaves the
     * fence off (the compiled default).
     */
    public static FenceSettings read(java.util.function.Function<String, String> source) {
        return parse(get(source, SETTING_FIREWALL), get(source, SETTING_ROOT_ROUTE), get(source, SETTING_VPN_NET),
                get(source, SETTING_DENY_SRC));
    }

    private static String get(java.util.function.Function<String, String> source, String name) {
        try {
            return source.apply(name);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static FenceSettings defaults() {
        return parse(null, null, null, null);
    }

    /** A dotted IPv4 address, or null. Leading zeros and anything but four plain numbers are refused. */
    public static String normalizeAddress(String s) {
        if (s == null) {
            return null;
        }
        String[] p = s.trim().split("\\.", -1);
        if (p.length != 4) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            String q = p[i];
            if (q.isEmpty() || q.length() > 3 || !q.chars().allMatch(c -> c >= '0' && c <= '9')
                    || (q.length() > 1 && q.charAt(0) == '0')) {
                return null;
            }
            if (Integer.parseInt(q) > 255) {
                return null;
            }
            out.append(i == 0 ? "" : ".").append(q);
        }
        return out.toString();
    }

    /** An IPv4 CIDR with the host bits cleared ("10.67.0.5/24" gives "10.67.0.0/24"), or null. Prefix 8..32 only. */
    public static String normalizeCidr(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        int slash = t.indexOf('/');
        if (slash < 0) {
            return null;
        }
        String addr = normalizeAddress(t.substring(0, slash));
        String pre = t.substring(slash + 1);
        if (addr == null || pre.isEmpty() || pre.length() > 2 || !pre.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return null;
        }
        int bits = Integer.parseInt(pre);
        if (bits < 8 || bits > 32) {
            return null;
        }
        String[] p = addr.split("\\.");
        long v = 0;
        for (String q : p) {
            v = (v << 8) | Integer.parseInt(q);
        }
        long mask = bits == 0 ? 0 : (0xFFFFFFFFL << (32 - bits)) & 0xFFFFFFFFL;
        v &= mask;
        return ((v >> 24) & 255) + "." + ((v >> 16) & 255) + "." + ((v >> 8) & 255) + "." + (v & 255) + "/" + bits;
    }
}
