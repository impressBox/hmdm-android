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

import java.util.ArrayList;
import java.util.List;

/**
 * The text protocol between the launcher and {@link EthernetShellMain} (pure). Command line:
 * {@code get <iface>} | {@code set <iface> dhcp} | {@code set <iface> static <address> <prefix> <gateway|-> <dns,dns|->}.
 * Answer on stdout, one line: {@code IBETH {json}} (the configuration, or {@code {"ok":true}} after a set) or
 * {@code IBETH {"error":"..."}}. Other lines (app_process noise) are ignored.
 */
public final class EthernetShellCodec {

    public static final String MAIN_CLASS = "com.hmdm.launcher.impressbox.netguard.EthernetShellMain";
    static final String PREFIX = "IBETH ";
    /** Placeholder for an absent gateway or an empty DNS list. */
    static final String NONE = "-";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private EthernetShellCodec() {
    }

    /** What the main was asked to do. */
    public static final class Request {
        public final boolean write;
        public final String iface;
        public final EthernetConfig config;

        Request(boolean write, String iface, EthernetConfig config) {
            this.write = write;
            this.iface = iface;
            this.config = config;
        }
    }

    /** The arguments of the main for this request, already checked; throws IllegalArgumentException when unsafe. */
    public static List<String> encode(boolean write, String iface, EthernetConfig c) {
        if (!EthernetRules.ifaceOk(iface)) {
            throw new IllegalArgumentException("bad interface name");
        }
        List<String> a = new ArrayList<>();
        a.add(write ? "set" : "get");
        a.add(iface);
        if (write) {
            if (c.dhcp) {
                a.add("dhcp");
            } else {
                String bad = EthernetRules.syntaxProblem(c);
                if (bad != null) {
                    throw new IllegalArgumentException(bad);
                }
                a.add("static");
                a.add(c.address);
                a.add(String.valueOf(c.prefix));
                a.add(c.gateway == null ? NONE : c.gateway);
                StringBuilder dns = new StringBuilder();
                for (String d : c.dns) {
                    dns.append(dns.length() == 0 ? "" : ",").append(d);
                }
                a.add(dns.length() == 0 ? NONE : dns.toString());
            }
        }
        return a;
    }

    /** Parses the arguments of the main; throws IllegalArgumentException with the reason. */
    public static Request decode(String[] args) {
        if (args.length < 2 || !EthernetRules.ifaceOk(args[1])) {
            throw new IllegalArgumentException("usage: get <iface> | set <iface> dhcp|static ...");
        }
        if ("get".equals(args[0]) && args.length == 2) {
            return new Request(false, args[1], null);
        }
        if ("set".equals(args[0]) && args.length == 3 && "dhcp".equals(args[2])) {
            return new Request(true, args[1], EthernetConfig.dhcp());
        }
        if ("set".equals(args[0]) && args.length == 7 && "static".equals(args[2])) {
            int prefix;
            try {
                prefix = Integer.parseInt(args[4]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("prefix is not a number");
            }
            List<String> dns = new ArrayList<>();
            if (!NONE.equals(args[6])) {
                for (String d : args[6].split(",")) {
                    dns.add(d);
                }
            }
            EthernetConfig c = EthernetConfig.staticIp(args[3], prefix, NONE.equals(args[5]) ? null : args[5], dns);
            String bad = EthernetRules.syntaxProblem(c);
            if (bad != null) {
                throw new IllegalArgumentException(bad);
            }
            return new Request(true, args[1], c);
        }
        throw new IllegalArgumentException("usage: get <iface> | set <iface> dhcp|static ...");
    }

    public static String okLine() {
        return PREFIX + "{\"ok\":true}";
    }

    public static String configLine(EthernetConfig c) {
        return PREFIX + c.toJson();
    }

    public static String errorLine(String message) {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("error", message == null ? "error" : message);
        return PREFIX + n;
    }

    /** The JSON of the last answer line in the output, null when there is none. */
    public static JsonNode lastAnswer(String output) {
        if (output == null) {
            return null;
        }
        JsonNode found = null;
        for (String line : output.split("\\r?\\n")) {
            if (line.startsWith(PREFIX)) {
                try {
                    JsonNode n = MAPPER.readTree(line.substring(PREFIX.length()));
                    if (n != null && n.isObject()) {
                        found = n;
                    }
                } catch (Exception e) {
                    // a damaged line is no answer
                }
            }
        }
        return found;
    }
}
