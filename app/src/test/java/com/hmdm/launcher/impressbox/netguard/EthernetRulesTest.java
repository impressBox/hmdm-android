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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class EthernetRulesTest {

    private static EthernetConfig st(String addr, int prefix, String gw, String... dns) {
        return EthernetConfig.staticIp(addr, prefix, gw, Arrays.asList(dns));
    }

    private static EthernetConfig good() {
        return st("192.168.1.20", 24, "192.168.1.1", "1.1.1.1", "8.8.8.8");
    }

    @Test
    public void goodConfigurationsPass() {
        assertNull(EthernetRules.check(good()));
        assertNull(EthernetRules.check(EthernetConfig.dhcp()));
        assertNull(EthernetRules.check(st("10.0.0.5", 8, "10.0.0.1", "10.0.0.2")));
        assertNull(EthernetRules.check(st("172.16.4.9", 30, "172.16.4.10", "9.9.9.9")));
        assertNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.1", "1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4")));
    }

    @Test
    public void addressRules() {
        assertNotNull(EthernetRules.check(st("0.0.0.0", 24, "192.168.1.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("255.255.255.255", 24, "192.168.1.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("127.0.0.1", 8, "127.0.0.2", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("224.0.0.5", 24, "224.0.0.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("239.1.1.1", 24, "239.1.1.2", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("240.1.1.1", 24, "240.1.1.2", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("0.1.2.3", 24, "0.1.2.4", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.0", 24, "192.168.1.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.255", 24, "192.168.1.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.20", "1.1.1.1")));
    }

    @Test
    public void textMustBePlainDottedIpv4() {
        for (String bad : new String[] {"", "192.168.1", "192.168.1.256", "192.168.01.20", "192.168.1.20 ", "1.2.3.4.5",
                "::1", "0x7f.0.0.1", "192.168.1.20;reboot", "-1.2.3.4", "a.b.c.d"}) {
            assertEquals(bad, -1, EthernetRules.parseIpv4(bad));
            assertNotNull(bad, EthernetRules.check(st(bad, 24, "192.168.1.1", "1.1.1.1")));
        }
        assertEquals(-1, EthernetRules.parseIpv4(null));
        assertEquals(0xC0A80114L, EthernetRules.parseIpv4("192.168.1.20"));
    }

    @Test
    public void prefixRange() {
        assertNotNull(EthernetRules.check(st("192.168.1.20", 7, "192.168.1.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 31, "192.168.1.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 32, "192.168.1.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 0, "192.168.1.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", -1, "192.168.1.1", "1.1.1.1")));
    }

    @Test
    public void gatewayMustBeAnotherHostOfTheSameSubnet() {
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.2.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, null, "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "0.0.0.0", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.0", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.255", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "255.255.255.255", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "127.0.0.1", "1.1.1.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "224.0.0.1", "1.1.1.1")));
        // a /22 holds 192.168.2.1 with 192.168.1.20? 192.168.0.0/22 = 0.0-3.255: yes
        assertNull(EthernetRules.check(st("192.168.1.20", 22, "192.168.2.1", "1.1.1.1")));
    }

    @Test
    public void dnsCountAndValues() {
        assertNotNull(EthernetRules.check(EthernetConfig.staticIp("192.168.1.20", 24, "192.168.1.1", Collections.<String>emptyList())));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.1", "1.1.1.1", "1.1.1.2", "1.1.1.3", "1.1.1.4", "1.1.1.5")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.1", "0.0.0.0")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.1", "255.255.255.255")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.1", "127.0.0.1")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.1", "224.0.0.251")));
        assertNotNull(EthernetRules.check(st("192.168.1.20", 24, "192.168.1.1", "1.1.1.1", "dns.example")));
    }

    @Test
    public void syntaxCheckIsLooserSoARestoreCanWriteBackWhatTheDeviceHad() {
        // a /32 with no gateway and no DNS would be refused as input but may be what the device had
        EthernetConfig odd = EthernetConfig.staticIp("10.1.2.3", 32, null, Collections.<String>emptyList());
        assertNotNull(EthernetRules.check(odd));
        assertNull(EthernetRules.syntaxProblem(odd));
        assertNotNull(EthernetRules.syntaxProblem(st("10.1.2.3;x", 24, null)));
        assertNotNull(EthernetRules.syntaxProblem(st("10.1.2.3", 33, null)));
    }

    @Test
    public void interfaceNames() {
        assertTrue(EthernetRules.ifaceOk("eth0"));
        assertTrue(EthernetRules.ifaceOk("eth10"));
        assertFalse(EthernetRules.ifaceOk(""));
        assertFalse(EthernetRules.ifaceOk("eth0;id"));
        assertFalse(EthernetRules.ifaceOk("../x"));
        assertFalse(EthernetRules.ifaceOk("0eth"));
        assertFalse(EthernetRules.ifaceOk("ETH0"));
        assertFalse(EthernetRules.ifaceOk("abcdefghijklmnop"));
        assertFalse(EthernetRules.ifaceOk(null));
    }

    @Test
    public void argsBecomeAConfiguration() throws Exception {
        ObjectMapper m = new ObjectMapper();
        EthernetConfig c = EthernetRules.fromArgs(m.readTree("{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,"
                + "\"gateway\":\"192.168.1.1\",\"dns\":[\"1.1.1.1\",\"8.8.8.8\"]}"));
        assertEquals(good().toString(), c.toString());
        assertTrue(EthernetRules.fromArgs(m.readTree("{\"mode\":\"dhcp\"}")).dhcp);
        assertNull(EthernetRules.fromArgs(m.readTree("{\"mode\":\"x\"}")));
    }

    @Test
    public void configurationJsonRoundTripAndComparison() throws Exception {
        EthernetConfig c = good();
        assertTrue(c.sameAs(EthernetConfig.fromJson(c.toJson())));
        assertTrue(EthernetConfig.dhcp().sameAs(EthernetConfig.fromJson(EthernetConfig.dhcp().toJson())));
        assertFalse(c.sameAs(EthernetConfig.dhcp()));
        assertFalse(c.sameAs(st("192.168.1.21", 24, "192.168.1.1", "1.1.1.1", "8.8.8.8")));
        assertFalse(c.sameAs(st("192.168.1.20", 24, "192.168.1.1", "8.8.8.8", "1.1.1.1")));
        assertFalse(c.sameAs(null));
        assertNull(EthernetConfig.fromJson(new ObjectMapper().readTree("{\"mode\":\"static\"}")));
        assertNull(EthernetConfig.fromJson(null));
    }
}
