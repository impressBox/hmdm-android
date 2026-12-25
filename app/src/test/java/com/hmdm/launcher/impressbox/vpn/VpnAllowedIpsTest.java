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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class VpnAllowedIpsTest {

    private static byte[] v4(int a, int b, int c, int d) {
        return new byte[]{(byte) a, (byte) b, (byte) c, (byte) d};
    }

    private static final List<byte[]> NONE = Collections.<byte[]>emptyList();

    private static void refused(String value, List<byte[]> guarded, String part) {
        VpnAllowedIps.Result r = VpnAllowedIps.check(value, guarded);
        assertFalse(value, r.ok());
        assertNull(r.value);
        assertTrue(r.problem, r.problem.contains(part));
    }

    @Test
    public void acceptsNormalRanges() {
        VpnAllowedIps.Result r = VpnAllowedIps.check("10.67.0.0/24, 10.66.0.0/16 192.0.2.7", NONE);
        assertTrue(r.problem, r.ok());
        assertEquals("10.67.0.0/24, 10.66.0.0/16, 192.0.2.7", r.value);
        assertTrue(VpnAllowedIps.check("2001:db8:1::/48", NONE).ok());
        assertTrue(VpnAllowedIps.check("2001:db8:1:2::/64,fd00::1", NONE).ok());
    }

    @Test
    public void refusesDefaultRoutes() {
        refused("0.0.0.0/0", NONE, "default route");
        refused("::/0", NONE, "default route");
        refused("10.67.0.0/24, 0.0.0.0/0", NONE, "default route");
    }

    @Test
    public void refusesShortPrefixes() {
        refused("10.0.0.0/8", NONE, "shorter than /16");
        refused("128.0.0.0/1", NONE, "shorter than /16");
        refused("2000::/3", NONE, "shorter than /48");
        refused("2001:db8::/32", NONE, "shorter than /48");
        assertTrue(VpnAllowedIps.check("10.66.0.0/16", NONE).ok());
        assertTrue(VpnAllowedIps.check("2001:db8:1::/48", NONE).ok());
    }

    @Test
    public void refusesUnparsable() {
        refused("", NONE, "empty");
        refused("  ,  ", NONE, "empty");
        refused("10.0.0.0/33", NONE, "bad prefix");
        refused("10.0.0.0/", NONE, "bad prefix");
        refused("10.0.0/24", NONE, "not an address");
        refused("10.0.0.256/24", NONE, "not an address");
        refused("example.com", NONE, "not an address");
        refused("2001:db8::/129", NONE, "bad prefix");
        refused("1:2:3:4:5:6:7:8:9/64", NONE, "not an address");
        refused("2001::db8::1/64", NONE, "not an address");
        refused("10.67.0.0/-1", NONE, "bad prefix");
    }

    @Test
    public void refusesRangesCoveringServers() {
        List<byte[]> guarded = Arrays.asList(v4(203, 0, 113, 10), v4(198, 51, 100, 20));
        refused("10.67.0.0/24, 203.0.113.0/24", guarded, "203.0.113.10");
        refused("198.51.0.0/16", guarded, "198.51.100.20");
        refused("203.0.113.10", guarded, "203.0.113.10");
        assertTrue(VpnAllowedIps.check("10.67.0.0/24, 203.0.114.0/24", guarded).ok());
    }

    @Test
    public void serverRuleIsPerFamily() {
        byte[] v6 = VpnAllowedIps.parseAddress("2001:db8:1::5");
        assertEquals(16, v6.length);
        refused("2001:db8:1::/48", Collections.singletonList(v6), "2001:db8:1:0:0:0:0:5");
        assertTrue(VpnAllowedIps.check("10.0.0.0/16", Collections.singletonList(v6)).ok());
        assertTrue(VpnAllowedIps.check("2001:db8:1::/48", Collections.singletonList(v4(10, 0, 0, 1))).ok());
        assertTrue(VpnAllowedIps.check("2001:db9:1::/48", Collections.singletonList(v6)).ok());
    }

    @Test
    public void coversHandlesNonByteBoundaries() {
        assertTrue(VpnAllowedIps.covers(v4(10, 64, 0, 0), 12, v4(10, 79, 255, 255)));
        assertFalse(VpnAllowedIps.covers(v4(10, 64, 0, 0), 12, v4(10, 80, 0, 0)));
        // host bits in the network part do not matter
        assertTrue(VpnAllowedIps.covers(v4(10, 66, 3, 4), 16, v4(10, 66, 200, 1)));
    }

    @Test
    public void parsesIpv6Forms() {
        assertEquals(16, VpnAllowedIps.parseAddress("::1").length);
        assertEquals(16, VpnAllowedIps.parseAddress("fe80::").length);
        assertEquals(16, VpnAllowedIps.parseAddress("1:2:3:4:5:6:7:8").length);
        assertEquals(16, VpnAllowedIps.parseAddress("::ffff:192.0.2.1").length);
        assertNull(VpnAllowedIps.parseAddress("1:2:3:4:5:6:7"));
        assertNull(VpnAllowedIps.parseAddress("fe80::1%eth0"));
        assertNull(VpnAllowedIps.parseAddress("12345::1"));
    }

    @Test
    public void tooManyEntriesRefused() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < VpnAllowedIps.MAX_ENTRIES + 1; i++) {
            sb.append("10.1.").append(i).append(".0/24,");
        }
        refused(sb.toString(), NONE, "more than");
    }

    // ---- decide: fail closed while a protected name does not resolve; DNS servers are protected (review N8, X5) ----

    private static final String DEFAULT = "10.66.0.0/24";
    private static final List<String> RESOLVED = Collections.<String>emptyList();

    @Test
    public void decideUsesTheListWhenEverythingResolvesAndNothingIsCovered() {
        VpnAllowedIps.Decision d = VpnAllowedIps.decide("10.67.0.0/16", DEFAULT, Arrays.asList(v4(192, 0, 2, 7)), RESOLVED);
        assertEquals("10.67.0.0/16", d.routes);
        assertNull(d.problem);
    }

    @Test
    public void decideFallsBackToTheDefaultWhenAServerNameDoesNotResolve() {
        // the list would cover the (unknown) server address: nothing can be compared, so it is not used
        List<String> unresolved = Arrays.asList("mdm.example.org", "log.example.org");
        VpnAllowedIps.Decision d = VpnAllowedIps.decide("10.0.0.0/16", DEFAULT, NONE, unresolved);
        assertEquals(DEFAULT, d.routes);
        assertTrue(d.problem, d.problem.contains("mdm.example.org"));
        assertTrue(d.problem, d.problem.contains("log.example.org"));
        assertTrue(d.problem, d.problem.contains("build default"));
        // also with other addresses known
        d = VpnAllowedIps.decide("10.67.0.0/24", DEFAULT, Arrays.asList(v4(192, 0, 2, 7)), Arrays.asList("mdm.example.org"));
        assertEquals(DEFAULT, d.routes);
        assertNotNull(d.problem);
    }

    @Test
    public void decideTakesTheBuildDefaultAsItIsEvenWhenNamesDoNotResolve() {
        VpnAllowedIps.Decision d = VpnAllowedIps.decide(" " + DEFAULT + " ", DEFAULT, NONE, Arrays.asList("mdm.example.org"));
        assertEquals(DEFAULT, d.routes.trim());
        assertNull(d.problem);
    }

    @Test
    public void decideRefusesARangeOverTheDnsServerOfTheUnderlyingNetwork() {
        // the caller adds the DNS servers of the non-VPN networks to the protected addresses
        List<byte[]> guarded = Arrays.asList(v4(192, 0, 2, 7), v4(192, 168, 1, 1));
        VpnAllowedIps.Decision d = VpnAllowedIps.decide("192.168.0.0/16", DEFAULT, guarded, RESOLVED);
        assertEquals(DEFAULT, d.routes);
        assertTrue(d.problem, d.problem.contains("192.168.1.1"));
        d = VpnAllowedIps.decide("192.168.7.0/24", DEFAULT, guarded, RESOLVED);
        assertEquals("192.168.7.0/24", d.routes);
        assertNull(d.problem);
    }

    @Test
    public void decideRefusesABadListWithTheDefault() {
        VpnAllowedIps.Decision d = VpnAllowedIps.decide("0.0.0.0/0", DEFAULT, NONE, RESOLVED);
        assertEquals(DEFAULT, d.routes);
        assertTrue(d.problem, d.problem.contains("default route"));
    }
}
