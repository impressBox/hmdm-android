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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The ADB exposure self-report: whether adbd on this device requires a key and on which addresses it answers (a connect from
 * the box to its own address goes over lo, so this is what adbd binds to, not a firewall result), plus the
 * few facts that explain it (build type, debuggable flag, a su binary, the network interfaces). Observability only: the
 * measurement changes nothing and never sends the launcher's public key (see {@code AdbExposureProbe}). Pure Java.
 *
 * <p>Refresh rules (constants below): the periodic task and the status heartbeat accept a result up to 30 minutes old,
 * getStatus accepts one up to 60 seconds old; an "adb exposure" event goes out when the result changes.
 */
public final class AdbExposure {

    public static final String EVENT_TYPE = "launcher.adb.exposure";
    public static final long PERIOD_MS = 30 * 60_000L;
    public static final long GET_STATUS_MAX_AGE_MS = 60_000L;
    public static final int PORT = 5555;
    /** Upper bound of probed addresses, so a device with many interfaces cannot make the measurement long. */
    public static final int MAX_ADDRESSES = 8;

    private AdbExposure() {
    }

    /** One network interface with IPv4 addresses (loopback excluded). */
    public static final class Iface {
        public final String name;
        public final String kind;
        public final boolean up;
        public final List<String> ipv4;
        /** Global and unique-local IPv6 addresses, without a zone; link-local and loopback are left out by the caller. */
        public final List<String> ipv6;

        public Iface(String name, boolean up, List<String> ipv4) {
            this(name, up, ipv4, null);
        }

        public Iface(String name, boolean up, List<String> ipv4, List<String> ipv6) {
            this.name = name;
            this.kind = kindOf(name);
            this.up = up;
            this.ipv4 = ipv4 == null ? Collections.<String>emptyList() : ipv4;
            this.ipv6 = ipv6 == null ? Collections.<String>emptyList() : ipv6;
        }
    }

    /** The answer of one own address. */
    public static final class Address {
        public final String iface;
        public final String kind;
        public final String address;
        /**
         * What adbd answers when the box connects to its own address: closed | key | none | unknown. A connection from the box to
         * its own LAN address is routed over lo, so this shows what adbd binds to and how it answers, NOT whether a firewall
         * would let other hosts in.
         */
        public final String state;
        /** Reserved for the packet-filter state of this address (a later task); null = not measured, left out of the report. */
        public final String filter;

        public Address(String iface, String kind, String address, String state) {
            this(iface, kind, address, state, null);
        }

        public Address(String iface, String kind, String address, String state, String filter) {
            this.iface = iface;
            this.kind = kind;
            this.address = address;
            this.state = state;
            this.filter = filter;
        }
    }

    /** Facts read without root. Null = not readable. */
    public static final class Facts {
        public String buildType;
        public Boolean debuggable;
        public Boolean adbEnabled;
        public boolean suPresent;
    }

    public static final class Report {
        public final long atMs;
        /** State of 127.0.0.1:5555. */
        public final String loopback;
        public final List<Address> addresses;
        public final List<Iface> interfaces;
        public final Facts facts;
        /** Reserved for the packet-filter state of the device (a later task); null = not measured, left out of the report. */
        public Map<String, Object> filter;

        public Report(long atMs, String loopback, List<Address> addresses, List<Iface> interfaces, Facts facts) {
            this.atMs = atMs;
            this.loopback = loopback;
            this.addresses = addresses == null ? Collections.<Address>emptyList() : addresses;
            this.interfaces = interfaces == null ? Collections.<Iface>emptyList() : interfaces;
            this.facts = facts == null ? new Facts() : facts;
        }
    }

    /**
     * The own addresses to probe: every IPv4 address of an interface that is up, in interface order, then every IPv6
     * address (global or unique-local; the adbd port may be open on IPv6 even where IPv4 is fenced), at most
     * {@link #MAX_ADDRESSES} together.
     */
    public static List<String[]> targets(List<Iface> interfaces) {
        List<String[]> out = new ArrayList<>();
        for (Iface i : interfaces) {
            if (!i.up) {
                continue;
            }
            for (String a : i.ipv4) {
                if (out.size() < MAX_ADDRESSES && a != null && !a.isEmpty() && !a.startsWith("127.")) {
                    out.add(new String[]{i.name, a});
                }
            }
        }
        for (Iface i : interfaces) {
            if (!i.up) {
                continue;
            }
            for (String a : i.ipv6) {
                if (out.size() < MAX_ADDRESSES && usableIpv6(a)) {
                    out.add(new String[]{i.name, a});
                }
            }
        }
        return out;
    }

    /** An IPv6 literal worth probing: not loopback, not link-local (fe80::/10), no zone, not empty. */
    public static boolean usableIpv6(String a) {
        if (a == null || a.isEmpty() || a.indexOf(':') < 0 || a.indexOf('%') >= 0) {
            return false;
        }
        String l = a.toLowerCase(Locale.ROOT);
        if (l.equals("::1") || l.equals("::") || l.startsWith("::ffff:")) {
            return false;
        }
        return !(l.startsWith("fe8") || l.startsWith("fe9") || l.startsWith("fea") || l.startsWith("feb"));
    }

    /** A coarse kind from the interface name; names differ between ROMs, so "other" is a normal answer. */
    public static String kindOf(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        if (n.startsWith("tun") || n.startsWith("wg") || n.startsWith("ppp")) {
            return "vpn";
        }
        if (n.startsWith("rndis") || n.startsWith("usb")) {
            return "usb";
        }
        if (n.startsWith("ap") || n.startsWith("softap") || n.startsWith("swlan") || n.matches("wlan[1-9].*")) {
            return "ap";
        }
        if (n.startsWith("p2p")) {
            return "wifi-direct";
        }
        if (n.startsWith("wlan")) {
            return "wifi";
        }
        if (n.startsWith("eth") || n.startsWith("en")) {
            return "ethernet";
        }
        if (n.startsWith("bt-pan") || n.startsWith("bnep")) {
            return "bluetooth";
        }
        if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("wwan")) {
            return "cellular";
        }
        return "other";
    }

    /** What decides whether a new event is due: the state of the port on every address and the facts that explain it. Not the time. */
    public static String signature(Report r) {
        StringBuilder b = new StringBuilder("lo=").append(r.loopback);
        for (Address a : r.addresses) {
            b.append('|').append(a.iface).append('/').append(a.address).append('=').append(a.state);
            if (a.filter != null) {
                b.append('~').append(a.filter);
            }
        }
        if (r.filter != null) {
            b.append("|filter=").append(r.filter);
        }
        b.append("|if");
        for (Iface i : r.interfaces) {
            b.append(',').append(i.name).append(i.up ? '+' : '-').append(i.ipv4);
            if (!i.ipv6.isEmpty()) {
                b.append("+v6").append(i.ipv6);
            }
        }
        Facts f = r.facts;
        b.append("|bt=").append(f.buildType).append(",dbg=").append(f.debuggable).append(",adb=").append(f.adbEnabled)
                .append(",su=").append(f.suPresent);
        return b.toString();
    }

    /** True when the answer of the port (loopback or any address) is "none": adbd answers without asking for a key. */
    public static boolean anyKeyless(Report r) {
        if ("none".equals(r.loopback)) {
            return true;
        }
        for (Address a : r.addresses) {
            if ("none".equals(a.state)) {
                return true;
            }
        }
        return false;
    }

    /** The "exposure" object of the launcher.status payload, of the exposure event and of getStatus. */
    public static Map<String, Object> toMap(Report r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("measuredAt", r.atMs / 1000);
        m.put("port", PORT);
        m.put("loopback", r.loopback);
        List<Object> addrs = new ArrayList<>();
        for (Address a : r.addresses) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("iface", a.iface);
            x.put("kind", a.kind);
            x.put("address", a.address);
            x.put("state", a.state);
            if (a.filter != null) {
                x.put("filter", a.filter);
            }
            addrs.add(x);
        }
        m.put("addresses", addrs);
        List<Object> ifs = new ArrayList<>();
        for (Iface i : r.interfaces) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("name", i.name);
            x.put("kind", i.kind);
            x.put("up", i.up);
            x.put("ipv4", new ArrayList<Object>(i.ipv4));
            if (!i.ipv6.isEmpty()) {
                x.put("ipv6", new ArrayList<Object>(i.ipv6));
            }
            ifs.add(x);
        }
        m.put("interfaces", ifs);
        Facts f = r.facts;
        if (f.buildType != null) {
            m.put("buildType", f.buildType);
        }
        if (f.debuggable != null) {
            m.put("debuggable", f.debuggable);
        }
        if (f.adbEnabled != null) {
            m.put("adbEnabled", f.adbEnabled);
        }
        m.put("suPresent", f.suPresent);
        if (r.filter != null) {
            m.put("filter", r.filter);
        }
        return m;
    }

    /** The compact form of the previous report for the event: states only. */
    public static Map<String, Object> previousMap(Report r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("loopback", r.loopback);
        Map<String, Object> a = new LinkedHashMap<>();
        for (Address x : r.addresses) {
            a.put(x.address, x.state);
        }
        m.put("addresses", a);
        return m;
    }

    /** One line for people. */
    public static String message(Report r) {
        StringBuilder b = new StringBuilder("adbd answers: loopback ").append(r.loopback);
        if (r.addresses.isEmpty()) {
            b.append(", no network address");
        }
        for (Address a : r.addresses) {
            b.append(", ").append(a.iface).append(' ').append(a.state);
        }
        return b.toString();
    }

    /** JSON text of a map built by {@link #toMap}: strings, booleans, numbers, lists and maps only. */
    public static String toJson(Object value) {
        StringBuilder b = new StringBuilder();
        json(b, value);
        return b.toString();
    }

    private static void json(StringBuilder b, Object v) {
        if (v == null) {
            b.append("null");
        } else if (v instanceof Boolean || v instanceof Number) {
            b.append(v);
        } else if (v instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!first) {
                    b.append(',');
                }
                first = false;
                json(b, String.valueOf(e.getKey()));
                b.append(':');
                json(b, e.getValue());
            }
            b.append('}');
        } else if (v instanceof List) {
            b.append('[');
            boolean first = true;
            for (Object o : (List<?>) v) {
                if (!first) {
                    b.append(',');
                }
                first = false;
                json(b, o);
            }
            b.append(']');
        } else {
            String s = String.valueOf(v);
            b.append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"' || c == '\\') {
                    b.append('\\').append(c);
                } else if (c < 0x20) {
                    b.append(String.format(Locale.US, "\\u%04x", (int) c));
                } else {
                    b.append(c);
                }
            }
            b.append('"');
        }
    }

    // ---- cache and change detection

    /** Receives a report that differs from the previous one (previous is null for the first). */
    public interface ChangeListener {
        void changed(Report previous, Report now);
    }

    /**
     * Holds the last report. {@link #get} measures only when the last one is older than the caller accepts; measurements never
     * overlap (one lock), so a getStatus during a periodic run waits for it and then gets that result.
     */
    public static final class Cache {
        private final Supplier<Report> measure;
        private final LongSupplier clockMs;
        private final ChangeListener listener;
        private Report last;
        private String lastSignature;

        public Cache(Supplier<Report> measure, LongSupplier clockMs, ChangeListener listener) {
            this.measure = measure;
            this.clockMs = clockMs;
            this.listener = listener;
        }

        public synchronized Report get(long maxAgeMs) {
            long now = clockMs.getAsLong();
            if (last != null && now >= last.atMs && now - last.atMs < maxAgeMs) {
                return last;
            }
            Report fresh = measure.get();
            Report previous = last;
            last = fresh;
            String sig = signature(fresh);
            boolean changed = lastSignature == null || !lastSignature.equals(sig);
            lastSignature = sig;
            if (changed && listener != null) {
                listener.changed(previous, fresh);
            }
            return fresh;
        }

        /** The last report without measuring; null before the first one. */
        public synchronized Report peek() {
            return last;
        }
    }
}
