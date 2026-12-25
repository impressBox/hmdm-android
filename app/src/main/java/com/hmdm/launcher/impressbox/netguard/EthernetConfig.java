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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One IPv4 Ethernet configuration: DHCP, or a static address with gateway and DNS servers. Immutable, no secrets. */
public final class EthernetConfig {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public final boolean dhcp;
    public final String address;
    public final int prefix;
    public final String gateway;
    public final List<String> dns;

    private EthernetConfig(boolean dhcp, String address, int prefix, String gateway, List<String> dns) {
        this.dhcp = dhcp;
        this.address = address;
        this.prefix = prefix;
        this.gateway = gateway;
        this.dns = dns;
    }

    public static EthernetConfig dhcp() {
        return new EthernetConfig(true, null, 0, null, Collections.<String>emptyList());
    }

    public static EthernetConfig staticIp(String address, int prefix, String gateway, List<String> dns) {
        return new EthernetConfig(false, address, prefix, gateway,
                Collections.unmodifiableList(new ArrayList<>(dns)));
    }

    public String mode() {
        return dhcp ? "dhcp" : "static";
    }

    /** True when both are the same setting; for DHCP only the mode counts (the leased address is not a setting). */
    public boolean sameAs(EthernetConfig o) {
        if (o == null || dhcp != o.dhcp) {
            return false;
        }
        return dhcp || (address.equals(o.address) && prefix == o.prefix && eq(gateway, o.gateway) && dns.equals(o.dns));
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    public ObjectNode toJson() {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("mode", mode());
        if (!dhcp) {
            n.put("address", address);
            n.put("prefix", prefix);
            if (gateway != null) {
                n.put("gateway", gateway);
            }
            ArrayNode d = n.putArray("dns");
            for (String s : dns) {
                d.add(s);
            }
        }
        return n;
    }

    /** Null when the node is not a configuration (no mode, or static without an address). */
    public static EthernetConfig fromJson(JsonNode n) {
        if (n == null || !n.isObject()) {
            return null;
        }
        String mode = n.path("mode").asText("");
        if ("dhcp".equals(mode)) {
            return dhcp();
        }
        if (!"static".equals(mode) || !n.path("address").isTextual() || !n.path("prefix").isInt()) {
            return null;
        }
        List<String> dns = new ArrayList<>();
        for (JsonNode d : n.path("dns")) {
            if (d.isTextual()) {
                dns.add(d.asText());
            }
        }
        return staticIp(n.path("address").asText(), n.path("prefix").asInt(),
                n.path("gateway").isTextual() ? n.path("gateway").asText() : null, dns);
    }

    @Override
    public String toString() {
        return toJson().toString();
    }
}
