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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;

import org.junit.Test;

public class NetStateTest {

    @Test
    public void proxyFromGlobalsReadsManualPacAndNone() {
        JsonNode m = NetState.parse(NetState.proxyFromGlobals("p.example", "3128", "a.b,c.d", null));
        assertEquals("manual", m.path("mode").asText());
        assertEquals("p.example", m.path("host").asText());
        assertEquals(3128, m.path("port").asInt());
        assertEquals("a.b,c.d", m.path("exclusion").asText());
        JsonNode pac = NetState.parse(NetState.proxyFromGlobals("", "", null, "http://x/p.pac"));
        assertEquals("pac", pac.path("mode").asText());
        assertEquals("none", NetState.parse(NetState.proxyFromGlobals(null, null, null, null)).path("mode").asText());
        assertEquals("none", NetState.parse(NetState.proxyFromGlobals("h", "notaport", null, null)).path("mode").asText());
        assertEquals("none", NetState.parse(NetState.proxyFromGlobals("h", "70000", null, null)).path("mode").asText());
    }

    @Test
    public void dnsFromGlobalsDefaultsToOpportunistic() {
        assertEquals("opportunistic", NetState.parse(NetState.dnsFromGlobals(null, null)).path("mode").asText());
        assertEquals("off", NetState.parse(NetState.dnsFromGlobals("off", null)).path("mode").asText());
        JsonNode h = NetState.parse(NetState.dnsFromGlobals("hostname", "dns.example"));
        assertEquals("hostname", h.path("mode").asText());
        assertEquals("dns.example", h.path("host").asText());
        // hostname without a specifier cannot be restored as hostname
        assertEquals("opportunistic", NetState.parse(NetState.dnsFromGlobals("hostname", "")).path("mode").asText());
    }

    @Test
    public void wifiStateKeepsIdsAndNoSecret() {
        String s = NetState.wifi("lab", 3, "home", 7);
        JsonNode n = NetState.parse(s);
        assertEquals(3, n.path("prevNetId").asInt());
        assertEquals("home", n.path("prevSsid").asText());
        assertEquals(7, n.path("addedId").asInt());
        assertFalse(s.contains("pass"));
        assertTrue(NetState.parse(NetState.wifi("lab", -1, null, -1)).path("prevSsid").isNull());
    }

    @Test
    public void ssidMatchingAndCleaning() {
        assertTrue(NetState.sameSsid("\"lab\"", "lab"));
        assertTrue(NetState.sameSsid("lab", "lab"));
        assertFalse(NetState.sameSsid("\"lab2\"", "lab"));
        assertFalse(NetState.sameSsid(null, "lab"));
        assertEquals("lab", NetState.cleanSsid("\"lab\""));
        assertNull(NetState.cleanSsid("<unknown ssid>"));
        assertNull(NetState.cleanSsid(null));
        assertNull(NetState.cleanSsid("\"\""));
    }

    @Test
    public void unreadableStateParsesToEmptyObject() {
        assertTrue(NetState.parse("not json").isObject());
        assertEquals(0, NetState.parse(null).size());
        assertEquals(0, NetState.parse("[1]").size());
    }

    @Test
    public void proxyMatchesComparesWhatTheSystemReports() {
        String wanted = NetState.proxy("manual", "Proxy.Example", 3128, "b.example, A.example", null);
        assertTrue(NetState.proxyMatches(wanted, NetState.proxy("manual", "proxy.example", 3128, "a.example,b.example", null)));
        assertFalse(NetState.proxyMatches(wanted, NetState.proxy("manual", "proxy.example", 3129, "a.example,b.example", null)));
        assertFalse(NetState.proxyMatches(wanted, NetState.proxy("manual", "other.example", 3128, "a.example,b.example", null)));
        assertFalse(NetState.proxyMatches(wanted, NetState.proxy("manual", "proxy.example", 3128, "a.example", null)));
        // an invalid proxy that Android dropped reads back as none
        assertFalse(NetState.proxyMatches(wanted, NetState.proxy("none", null, 0, null, null)));
        String pac = NetState.proxy("pac", null, 0, null, "http://x/p.pac");
        assertTrue(NetState.proxyMatches(pac, NetState.proxy("pac", null, 0, null, "http://x/p.pac")));
        assertFalse(NetState.proxyMatches(pac, NetState.proxy("pac", null, 0, null, "http://x/q.pac")));
        assertFalse(NetState.proxyMatches(pac, NetState.proxy("none", null, 0, null, null)));
        assertTrue(NetState.proxyMatches(NetState.proxy("none", null, 0, null, null), NetState.proxy("none", null, 0, null, null)));
    }
}
