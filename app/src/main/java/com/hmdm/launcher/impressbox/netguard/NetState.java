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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The restore state of the three guarded commands as the opaque text the guard keeps in its record. Pure; no secrets
 * (a Wi-Fi passphrase is never part of a state, only SSID and ids). Parsing never throws: an unreadable text gives an
 * empty node, so a restore of a damaged record does nothing instead of crashing.
 */
public final class NetState {

    public static final String WIFI = "wifiAdd";
    public static final String PROXY = "setProxy";
    public static final String DNS = "setPrivateDns";
    public static final String ETHERNET = "ethernetSet";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private NetState() {
    }

    /** prevNetId -1 and prevSsid null when Wi-Fi was not connected; addedId -1 until the network is added. */
    public static String wifi(String ssid, int prevNetId, String prevSsid, int addedId) {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("ssid", ssid);
        n.put("prevNetId", prevNetId);
        if (prevSsid == null) {
            n.putNull("prevSsid");
        } else {
            n.put("prevSsid", prevSsid);
        }
        n.put("addedId", addedId);
        return n.toString();
    }

    /** mode none | manual | pac, as the device had it. */
    public static String proxy(String mode, String host, int port, String exclusion, String pacUrl) {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("mode", mode);
        if (host != null) {
            n.put("host", host);
        }
        if (port > 0) {
            n.put("port", port);
        }
        if (exclusion != null && !exclusion.isEmpty()) {
            n.put("exclusion", exclusion);
        }
        if (pacUrl != null) {
            n.put("pacUrl", pacUrl);
        }
        return n.toString();
    }

    /** The previous proxy from the global settings (http_proxy host/port, exclusion list, PAC url); any may be null. */
    public static String proxyFromGlobals(String host, String port, String exclusion, String pacUrl) {
        if (pacUrl != null && !pacUrl.trim().isEmpty()) {
            return proxy("pac", null, 0, null, pacUrl.trim());
        }
        int p = 0;
        try {
            p = port == null ? 0 : Integer.parseInt(port.trim());
        } catch (NumberFormatException e) {
            p = 0;
        }
        if (host != null && !host.trim().isEmpty() && p > 0 && p <= 65535) {
            return proxy("manual", host.trim(), p, exclusion, null);
        }
        return proxy("none", null, 0, null, null);
    }

    /**
     * True when the proxy the system reports ({@code actual}: the state text of what was read back) is the wanted one.
     * Manual: same host (any case), port and exclusion entries; PAC: same URL; none: neither a host nor a PAC URL.
     */
    public static boolean proxyMatches(String wanted, String actual) {
        JsonNode w = parse(wanted);
        JsonNode a = parse(actual);
        String mode = w.path("mode").asText("none");
        if (!mode.equals(a.path("mode").asText("none"))) {
            return false;
        }
        if ("manual".equals(mode)) {
            return w.path("host").asText("").equalsIgnoreCase(a.path("host").asText(""))
                    && w.path("port").asInt(0) == a.path("port").asInt(0)
                    && exclusionSet(w.path("exclusion").asText("")).equals(exclusionSet(a.path("exclusion").asText("")));
        }
        if ("pac".equals(mode)) {
            return w.path("pacUrl").asText("").equals(a.path("pacUrl").asText(""));
        }
        return true;
    }

    private static java.util.Set<String> exclusionSet(String csv) {
        java.util.Set<String> out = new java.util.TreeSet<>();
        for (String e : csv.split(",")) {
            if (!e.trim().isEmpty()) {
                out.add(e.trim().toLowerCase(java.util.Locale.ROOT));
            }
        }
        return out;
    }

    /** mode off | opportunistic | hostname. */
    public static String dns(String mode, String host) {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("mode", mode);
        if (host != null && !host.isEmpty()) {
            n.put("host", host);
        }
        return n.toString();
    }

    /** From Settings.Global private_dns_mode / private_dns_specifier; an unset mode is Android's default, opportunistic. */
    public static String dnsFromGlobals(String mode, String specifier) {
        String m = mode == null ? "" : mode.trim().toLowerCase(java.util.Locale.ROOT);
        if ("off".equals(m)) {
            return dns("off", null);
        }
        if ("hostname".equals(m) && specifier != null && !specifier.trim().isEmpty()) {
            return dns("hostname", specifier.trim());
        }
        return dns("opportunistic", null);
    }

    /**
     * The Ethernet configuration as it was before the change, with the interface and the route that read it (the restore
     * writes through the same route). No secrets.
     */
    public static String ethernet(String iface, String routeId, EthernetConfig previous) {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("iface", iface);
        n.put("route", routeId);
        n.set("config", previous.toJson());
        return n.toString();
    }

    /** The parsed state, an empty object when the text is not usable. */
    public static JsonNode parse(String state) {
        try {
            JsonNode n = state == null ? null : MAPPER.readTree(state);
            return n != null && n.isObject() ? n : MAPPER.createObjectNode();
        } catch (Exception e) {
            return MAPPER.createObjectNode();
        }
    }

    /** Wi-Fi SSIDs in WifiConfiguration are quoted when they are text. */
    public static String quoteSsid(String ssid) {
        return "\"" + ssid + "\"";
    }

    /** True when the SSID of a configuration (quoted or not) is this SSID. */
    public static boolean sameSsid(String configSsid, String ssid) {
        if (configSsid == null || ssid == null) {
            return false;
        }
        return configSsid.equals(quoteSsid(ssid)) || configSsid.equals(ssid);
    }

    /** The SSID of WifiInfo.getSsid() without quotes; null for the "unknown" placeholder or none. */
    public static String cleanSsid(String wifiInfoSsid) {
        if (wifiInfoSsid == null) {
            return null;
        }
        String s = wifiInfoSsid;
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        if (s.isEmpty() || "<unknown ssid>".equals(s) || "0x".equals(s)) {
            return null;
        }
        return s;
    }
}
