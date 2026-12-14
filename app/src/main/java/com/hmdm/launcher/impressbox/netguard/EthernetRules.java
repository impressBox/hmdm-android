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

package com.hmdm.launcher.impressbox.netguard;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Input rules of {@code ethernetSet}, pure. The shape of the arguments (types, ranges) is checked by the command
 * verifier; this class checks what the numbers mean, before anything is written: addresses are plain dotted IPv4, none
 * is 0.0.0.0, the limited broadcast, loopback, multicast or class E; the address is a host of its subnet (not the network
 * or the broadcast address); the gateway is another host of the same subnet; 1 to 4 DNS servers.
 */
public final class EthernetRules {

    public static final String DEFAULT_IFACE = "eth0";
    public static final int MIN_PREFIX = 8;
    public static final int MAX_PREFIX = 30;
    public static final int MAX_DNS = 4;

    private static final Pattern IFACE = Pattern.compile("[a-z][a-z0-9]{0,14}");
    private static final Pattern DOTTED = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");

    private EthernetRules() {
    }

    public static boolean ifaceOk(String iface) {
        return iface != null && IFACE.matcher(iface).matches();
    }

    /** The address as an unsigned 32-bit value, or -1 when the text is not plain dotted IPv4 (no leading zeros). */
    public static long parseIpv4(String s) {
        if (s == null) {
            return -1;
        }
        java.util.regex.Matcher m = DOTTED.matcher(s);
        if (!m.matches()) {
            return -1;
        }
        long v = 0;
        for (int i = 1; i <= 4; i++) {
            String part = m.group(i);
            if (part.length() > 1 && part.charAt(0) == '0') {
                return -1;
            }
            int o = Integer.parseInt(part);
            if (o > 255) {
                return -1;
            }
            v = (v << 8) | o;
        }
        return v;
    }

    /** Null when the value may be an address of a host or a server; else why not. */
    static String unicastProblem(long v) {
        if (v < 0) {
            return "not a dotted IPv4 address";
        }
        int first = (int) (v >> 24);
        if (v == 0) {
            return "0.0.0.0";
        }
        if (v == 0xFFFFFFFFL) {
            return "broadcast address";
        }
        if (first == 0) {
            return "this-network address (0.x.x.x)";
        }
        if (first == 127) {
            return "loopback address";
        }
        if (first >= 224 && first <= 239) {
            return "multicast address";
        }
        if (first >= 240) {
            return "reserved address (class E)";
        }
        return null;
    }

    /** Null when the configuration may be written, else why not. DHCP always may. */
    public static String check(EthernetConfig c) {
        if (c == null) {
            return "no configuration";
        }
        if (c.dhcp) {
            return null;
        }
        long addr = parseIpv4(c.address);
        String p = unicastProblem(addr);
        if (p != null) {
            return "address: " + p;
        }
        if (c.prefix < MIN_PREFIX || c.prefix > MAX_PREFIX) {
            return "prefix must be " + MIN_PREFIX + "-" + MAX_PREFIX;
        }
        long mask = (0xFFFFFFFFL << (32 - c.prefix)) & 0xFFFFFFFFL;
        long network = addr & mask;
        long broadcast = network | (~mask & 0xFFFFFFFFL);
        if (addr == network) {
            return "address is the network address of its subnet";
        }
        if (addr == broadcast) {
            return "address is the broadcast address of its subnet";
        }
        if (c.gateway == null) {
            return "gateway is missing";
        }
        long gw = parseIpv4(c.gateway);
        p = unicastProblem(gw);
        if (p != null) {
            return "gateway: " + p;
        }
        if ((gw & mask) != network) {
            return "gateway is not in the subnet of the address";
        }
        if (gw == addr) {
            return "gateway is the address itself";
        }
        if (gw == network || gw == broadcast) {
            return "gateway is the network or broadcast address of the subnet";
        }
        if (c.dns.isEmpty() || c.dns.size() > MAX_DNS) {
            return "dns needs 1-" + MAX_DNS + " servers";
        }
        for (String d : c.dns) {
            p = unicastProblem(parseIpv4(d));
            if (p != null) {
                return "dns " + d + ": " + p;
            }
        }
        return null;
    }

    /**
     * Null when the text of a configuration is safe to put on a command line and means something (plain IPv4 values,
     * prefix 0-32). Looser than {@link #check}: a restore must be able to write back whatever the device had.
     */
    public static String syntaxProblem(EthernetConfig c) {
        if (c == null) {
            return "no configuration";
        }
        if (c.dhcp) {
            return null;
        }
        if (parseIpv4(c.address) < 0) {
            return "address is not dotted IPv4";
        }
        if (c.prefix < 0 || c.prefix > 32) {
            return "prefix is out of range";
        }
        if (c.gateway != null && parseIpv4(c.gateway) < 0) {
            return "gateway is not dotted IPv4";
        }
        if (c.dns.size() > 8) {
            return "too many dns servers";
        }
        for (String d : c.dns) {
            if (parseIpv4(d) < 0) {
                return "dns is not dotted IPv4";
            }
        }
        return null;
    }

    /** The configuration of the command arguments; null when {@code mode} is neither (the verifier refuses that first). */
    public static EthernetConfig fromArgs(JsonNode a) {
        String mode = a.path("mode").asText("");
        if ("dhcp".equals(mode)) {
            return EthernetConfig.dhcp();
        }
        if (!"static".equals(mode)) {
            return null;
        }
        List<String> dns = new ArrayList<>();
        for (JsonNode d : a.path("dns")) {
            dns.add(d.asText());
        }
        return EthernetConfig.staticIp(a.path("address").asText(""), a.path("prefix").asInt(-1),
                a.path("gateway").asText(null), dns);
    }
}
