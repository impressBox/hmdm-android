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
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandResult;

import java.util.ArrayList;
import java.util.List;

/**
 * Decisions of the three guarded commands, free of Android calls: where each is offered, what a guard outcome means as
 * a command result, when a waiting result is overdue.
 *
 * <p>Wi-Fi by Android level (WifiManager reference: addNetwork, enableNetwork, removeNetwork, getConfiguredNetworks and
 * reconnect, all deprecated in API 29): below 29 any app with CHANGE_WIFI_STATE may use them. From 29 an app targeting
 * 29 or higher gets -1/false from them "except Device Owner (DO), Profile Owner (PO) and system apps", so the launcher
 * (target 34) may use the legacy calls only while it is device owner. WifiNetworkSuggestion and WifiNetworkSpecifier
 * are not usable: a suggestion is not a switch now and is not removable by SSID with certainty, a specifier is a
 * per-app request that does not change the system's connection. So the command is offered on 26+ for the device
 * owner and nowhere else.
 * (https://developer.android.com/reference/android/net/wifi/WifiManager)</p>
 */
public final class NetCommandRules {

    /** Extra seconds after verifySeconds before a result that waits for the guard counts as lost. */
    public static final long PENDING_MARGIN_SECONDS = 180;

    private NetCommandRules() {
    }

    /** Where a command is offered: Android level and device owner. Unknown names are never offered. */
    public static boolean offered(String cmd, int sdk, boolean deviceOwner) {
        if (!deviceOwner) {
            return false;
        }
        switch (cmd) {
            case NetState.WIFI:
            case NetState.PROXY:
                return sdk >= 26;
            case NetState.DNS:
                return sdk >= 29;
            default:
                // ethernetSet is not offered by level or device owner but by device class: EthernetClasses (empty until proven)
                return false;
        }
    }

    /** The guarded commands offered here, for getCapabilities. */
    public static List<String> offeredCommands(int sdk, boolean deviceOwner) {
        List<String> out = new ArrayList<>();
        for (String c : new String[] {NetState.WIFI, NetState.PROXY, NetState.DNS}) {
            if (offered(c, sdk, deviceOwner)) {
                out.add(c);
            }
        }
        return out;
    }

    /** Null when the Wi-Fi security is possible on this level, else why not. WPA3-SAE needs Android 10. */
    public static String wifiSecurityProblem(String security, int sdk) {
        if ("wpa3-sae".equals(security) && sdk < 29) {
            return "wpa3-sae needs Android 10";
        }
        return null;
    }

    /**
     * Null when wifiAdd may start, else why not. The configured-network list (and the id of the connected network) is
     * hidden from the launcher when location is off or not permitted (Android 10+), and an empty list can also mean
     * "not loaded yet"; the restore of a failed change depends on that list, so the command does not start without it.
     *
     * @param locationUsable location mode on and the location permission granted (always true below Android 10)
     * @param connected      Wi-Fi is connected to a network now
     * @param listSize       size of the configured-network list as the launcher sees it
     */
    public static String wifiListProblem(int sdk, boolean locationUsable, boolean connected, int listSize) {
        if (sdk >= 29 && !locationUsable) {
            return "location is off or not permitted: the launcher cannot see the configured Wi-Fi networks, so a failed "
                    + "change could not be undone";
        }
        if (connected && listSize <= 0) {
            return "the list of configured Wi-Fi networks is empty while Wi-Fi is connected: it is hidden from the launcher";
        }
        return null;
    }

    /** True when an empty configured-network list really means "no networks" (Wi-Fi on and the list visible). */
    public static boolean emptyWifiListTrusted(int sdk, boolean wifiEnabled, boolean locationUsable) {
        return wifiEnabled && (sdk < 29 || locationUsable);
    }

    /**
     * True when setPrivateDns writes a secure setting (needs L1, WRITE_SECURE_SETTINGS): setting "off", and also setting
     * anything else while the CURRENT mode is "off", because the rollback then has to write "off" back.
     */
    public static boolean dnsNeedsL1(String currentState, String newMode) {
        return "off".equals(newMode) || "off".equals(NetState.parse(currentState).path("mode").asText(""));
    }

    private static final java.util.regex.Pattern HOST = java.util.regex.Pattern.compile(
            "[A-Za-z0-9]+(-[A-Za-z0-9]+)*(\\.[A-Za-z0-9]+(-[A-Za-z0-9]+)*)*");
    private static final java.util.regex.Pattern EXCLUSION = java.util.regex.Pattern.compile(
            "(\\*\\.|\\.)?[A-Za-z0-9]+(-[A-Za-z0-9]+)*(\\.[A-Za-z0-9]+(-[A-Za-z0-9]+)*)*");

    /** True for a host name or an IPv4 address the system accepts as a proxy host (no IPv6 literal, no port, no spaces). */
    public static boolean proxyHostOk(String host) {
        return host != null && host.length() <= 253 && HOST.matcher(host).matches();
    }

    /** True for one proxy-exclusion entry: a host or domain, optionally with a leading "*." or ".". */
    public static boolean proxyExclusionOk(String entry) {
        return entry != null && entry.length() <= 253 && EXCLUSION.matcher(entry).matches();
    }

    /**
     * Null when the proxy arguments are usable by the system, else why not. Android silently ignores a global proxy it
     * considers invalid, which would look like a kept change.
     */
    public static String proxyProblem(String mode, String host, int port, List<String> exclusion, String pacUrl) {
        if ("manual".equals(mode)) {
            if (!proxyHostOk(host)) {
                return "the proxy host is not a valid host name or IPv4 address";
            }
            if (port < 1 || port > 65535) {
                return "the proxy port is out of range";
            }
            if (exclusion != null) {
                for (String e : exclusion) {
                    if (!proxyExclusionOk(e == null ? null : e.trim())) {
                        return "an entry of the exclusion list is not a host or domain";
                    }
                }
            }
        } else if ("pac".equals(mode)) {
            if (pacUrl == null || !(pacUrl.startsWith("http://") || pacUrl.startsWith("https://"))
                    || pacUrl.length() > 1000 || pacUrl.matches(".*\\s.*")) {
                return "the PAC address is not an http or https URL";
            }
        }
        return null;
    }

    /** UTC seconds after which a waiting result is given up (verify window plus margin). */
    public static long pendingDeadlineSeconds(long nowSeconds, int verifySeconds) {
        return nowSeconds + NetworkGuard.clampVerifySeconds(verifySeconds) + PENDING_MARGIN_SECONDS;
    }

    /** What the guard's outcome means for the command with its id. */
    public static CommandResult toResult(NetworkGuard.Outcome o) {
        ObjectNode d = CommandResult.newData();
        d.put("probes", o.probes);
        d.put("waitedMs", o.waitedMs);
        if (o.recovered) {
            d.put("recovered", true);
        }
        JsonNode s = NetState.parse(o.previous);
        switch (o.kind) {
            case NetState.WIFI:
                if (s.path("addedId").asInt(-1) >= 0 && o.verdict == NetworkGuard.Verdict.KEPT) {
                    d.put("networkId", s.path("addedId").asInt());
                }
                if (s.path("prevSsid").isTextual()) {
                    d.put("previousSsid", s.path("prevSsid").asText());
                }
                break;
            case NetState.PROXY: {
                ObjectNode p = d.putObject("previous");
                p.put("mode", s.path("mode").asText("none"));
                putIf(p, "host", s.path("host"));
                putIf(p, "port", s.path("port"));
                putIf(p, "pacUrl", s.path("pacUrl"));
                break;
            }
            case NetState.DNS:
                d.put("previousMode", s.path("mode").asText("opportunistic"));
                putIf(d, "previousHost", s.path("host"));
                break;
            case NetState.ETHERNET: {
                if (s.has("route")) {
                    d.put("route", s.path("route").asText());
                }
                if (s.has("iface")) {
                    d.put("iface", s.path("iface").asText());
                }
                if (s.path("config").isObject()) {
                    d.set("previous", s.path("config"));
                }
                break;
            }
            default:
                break;
        }
        String message;
        switch (o.verdict) {
            case KEPT:
                message = o.recovered ? "kept: HMDM answered after the launcher restarted" : "kept: HMDM answered";
                break;
            case ROLLED_BACK:
                message = o.recovered ? "restored after a restart: " + o.detail : "rolled back: " + o.detail;
                break;
            default:
                message = o.detail;
                break;
        }
        return new CommandResult(o.verdict.code, message, d);
    }

    private static void putIf(ObjectNode to, String name, JsonNode v) {
        if (v.isTextual()) {
            to.put(name, v.asText());
        } else if (v.isIntegralNumber()) {
            to.put(name, v.asInt());
        }
    }

    /** The code for a refusal before the guard starts. */
    public static CommandResult refused(String why) {
        return CommandResult.of(CommandCode.REFUSED, why);
    }
}
