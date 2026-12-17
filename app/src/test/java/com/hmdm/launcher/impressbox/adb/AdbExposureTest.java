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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class AdbExposureTest {

    private static AdbExposure.Facts facts() {
        AdbExposure.Facts f = new AdbExposure.Facts();
        f.buildType = "user";
        f.debuggable = false;
        f.adbEnabled = true;
        f.suPresent = false;
        return f;
    }

    private static AdbExposure.Report report(long at, String lo, String lan) {
        List<AdbExposure.Iface> ifs = Arrays.asList(new AdbExposure.Iface("eth0", true, Arrays.asList("192.0.2.10")));
        return new AdbExposure.Report(at, lo, Arrays.asList(new AdbExposure.Address("eth0", "ethernet", "192.0.2.10", lan)), ifs,
                facts());
    }

    @Test
    public void targetsAreUpNonLoopbackIpv4AndCapped() {
        List<AdbExposure.Iface> ifs = new ArrayList<>();
        ifs.add(new AdbExposure.Iface("eth0", true, Arrays.asList("192.0.2.10")));
        ifs.add(new AdbExposure.Iface("wlan0", false, Arrays.asList("192.0.2.20")));
        ifs.add(new AdbExposure.Iface("lo2", true, Arrays.asList("127.0.0.2")));
        List<String[]> t = AdbExposure.targets(ifs);
        assertEquals(1, t.size());
        assertEquals("eth0", t.get(0)[0]);
        assertEquals("192.0.2.10", t.get(0)[1]);
        List<String> many = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            many.add("198.51.100." + i);
        }
        assertEquals(AdbExposure.MAX_ADDRESSES,
                AdbExposure.targets(Arrays.asList(new AdbExposure.Iface("eth1", true, many))).size());
    }

    @Test
    public void interfaceKinds() {
        assertEquals("ethernet", AdbExposure.kindOf("eth0"));
        assertEquals("wifi", AdbExposure.kindOf("wlan0"));
        assertEquals("ap", AdbExposure.kindOf("wlan1"));
        assertEquals("ap", AdbExposure.kindOf("ap0"));
        assertEquals("ap", AdbExposure.kindOf("swlan0"));
        assertEquals("usb", AdbExposure.kindOf("rndis0"));
        assertEquals("vpn", AdbExposure.kindOf("tun0"));
        assertEquals("vpn", AdbExposure.kindOf("wg0"));
        assertEquals("cellular", AdbExposure.kindOf("rmnet_data0"));
        assertEquals("other", AdbExposure.kindOf("dummy0"));
        assertEquals("other", AdbExposure.kindOf(null));
    }

    @Test
    public void signatureIgnoresTimeAndSeesStateAndFacts() {
        assertEquals(AdbExposure.signature(report(1, "key", "key")), AdbExposure.signature(report(999, "key", "key")));
        assertNotEquals(AdbExposure.signature(report(1, "key", "key")), AdbExposure.signature(report(1, "key", "none")));
        assertNotEquals(AdbExposure.signature(report(1, "key", "key")), AdbExposure.signature(report(1, "closed", "key")));
        AdbExposure.Report r = report(1, "key", "key");
        r.facts.suPresent = true;
        assertNotEquals(AdbExposure.signature(report(1, "key", "key")), AdbExposure.signature(r));
    }

    @Test
    public void mapHoldsTheStatesAndTheFacts() {
        Map<String, Object> m = AdbExposure.toMap(report(5000, "key", "none"));
        assertEquals(5L, m.get("measuredAt"));
        assertEquals(5555, m.get("port"));
        assertEquals("key", m.get("loopback"));
        assertEquals("user", m.get("buildType"));
        assertEquals(false, m.get("debuggable"));
        assertEquals(true, m.get("adbEnabled"));
        assertEquals(false, m.get("suPresent"));
        assertEquals(1, ((List<?>) m.get("addresses")).size());
        assertEquals(1, ((List<?>) m.get("interfaces")).size());
        AdbExposure.Report unread = new AdbExposure.Report(1, "unknown", null, null, null);
        Map<String, Object> u = AdbExposure.toMap(unread);
        assertFalse(u.containsKey("buildType"));
        assertFalse(u.containsKey("debuggable"));
    }

    @Test
    public void jsonIsEscaped() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("a", "x\"y\\z");
        m.put("b", Arrays.asList(1, true));
        assertEquals("{\"a\":\"x\\\"y\\\\z\",\"b\":[1,true]}", AdbExposure.toJson(m));
    }

    @Test
    public void keylessAnswerIsFlagged() {
        assertTrue(AdbExposure.anyKeyless(report(1, "key", "none")));
        assertTrue(AdbExposure.anyKeyless(report(1, "none", "key")));
        assertFalse(AdbExposure.anyKeyless(report(1, "key", "key")));
        assertFalse(AdbExposure.anyKeyless(report(1, "closed", "unknown")));
    }

    @Test
    public void cacheMeasuresOnlyWhenTheLastResultIsOlderThanTheCallerAccepts() {
        AtomicLong clock = new AtomicLong(1_000_000);
        AtomicInteger runs = new AtomicInteger();
        AdbExposure.Cache cache = new AdbExposure.Cache(() -> {
            runs.incrementAndGet();
            return report(clock.get(), "key", "key");
        }, clock::get, null);
        AdbExposure.Report first = cache.get(AdbExposure.PERIOD_MS);
        assertEquals(1, runs.get());
        clock.addAndGet(AdbExposure.GET_STATUS_MAX_AGE_MS - 1);
        assertSame(first, cache.get(AdbExposure.GET_STATUS_MAX_AGE_MS));
        assertEquals(1, runs.get());
        clock.addAndGet(1);
        cache.get(AdbExposure.GET_STATUS_MAX_AGE_MS); // 60 s old: new measurement for getStatus
        assertEquals(2, runs.get());
        clock.addAndGet(AdbExposure.PERIOD_MS - 1);
        cache.get(AdbExposure.PERIOD_MS); // heartbeat and task accept 30 min
        assertEquals(2, runs.get());
        clock.addAndGet(1);
        cache.get(AdbExposure.PERIOD_MS);
        assertEquals(3, runs.get());
        assertNull(new AdbExposure.Cache(() -> null, clock::get, null).peek());
    }

    @Test
    public void listenerHearsTheFirstResultAndEveryChangeOnly() {
        AtomicLong clock = new AtomicLong(1_000_000);
        final String[] answer = {"key"};
        List<String> heard = new ArrayList<>();
        AdbExposure.Cache cache = new AdbExposure.Cache(() -> report(clock.get(), "key", answer[0]), clock::get,
                (previous, now) -> heard.add((previous == null ? "-" : previous.addresses.get(0).state) + ">" + now.addresses.get(0).state));
        cache.get(0);
        clock.addAndGet(10);
        cache.get(0); // same answer
        answer[0] = "none";
        clock.addAndGet(10);
        cache.get(0);
        clock.addAndGet(10);
        cache.get(0);
        assertEquals(Arrays.asList("->key", "key>none"), heard);
    }

    @Test
    public void filterFieldIsReservedAndLeftOutUntilSet() {
        AdbExposure.Report r = report(1, "key", "key");
        Map<String, Object> m = AdbExposure.toMap(r);
        assertFalse(m.containsKey("filter"));
        assertFalse(((Map<?, ?>) ((List<?>) m.get("addresses")).get(0)).containsKey("filter"));
        AdbExposure.Report f = new AdbExposure.Report(1, "key", Arrays.asList(
                new AdbExposure.Address("eth0", "ethernet", "192.0.2.10", "key", "drop")), null, facts());
        f.filter = new java.util.LinkedHashMap<>();
        f.filter.put("rules", 3);
        assertEquals("drop", ((Map<?, ?>) ((List<?>) AdbExposure.toMap(f).get("addresses")).get(0)).get("filter"));
        assertTrue(AdbExposure.toMap(f).containsKey("filter"));
        assertNotEquals(AdbExposure.signature(r), AdbExposure.signature(f));
    }

    @Test
    public void messageNamesLoopbackAndInterfaces() {
        assertEquals("adbd answers: loopback key, eth0 none", AdbExposure.message(report(1, "key", "none")));
        assertEquals("adbd answers: loopback closed, no network address",
                AdbExposure.message(new AdbExposure.Report(1, "closed", Collections.<AdbExposure.Address>emptyList(), null, null)));
    }

    @Test
    public void ipv6AddressesAreTargetsAfterTheIpv4OnesButLinkLocalAndLoopbackAreNot() {
        List<AdbExposure.Iface> ifs = new ArrayList<>();
        ifs.add(new AdbExposure.Iface("eth0", true, Arrays.asList("192.0.2.10"),
                Arrays.asList("2001:db8::10", "fe80::1", "::1", "fd00::5", "2001:db8::10%eth0", "::ffff:192.0.2.1")));
        ifs.add(new AdbExposure.Iface("wlan0", false, Arrays.asList(), Arrays.asList("2001:db8::20")));
        List<String[]> t = AdbExposure.targets(ifs);
        assertEquals(3, t.size());
        assertEquals("192.0.2.10", t.get(0)[1]);
        assertEquals("2001:db8::10", t.get(1)[1]);
        assertEquals("fd00::5", t.get(2)[1]);
    }

    @Test
    public void ipv6AddressesCountAgainstTheCap() {
        List<String> v4 = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            v4.add("198.51.100." + i);
        }
        List<AdbExposure.Iface> ifs = Arrays.asList(new AdbExposure.Iface("eth0", true, v4,
                Arrays.asList("2001:db8::1", "2001:db8::2", "2001:db8::3")));
        List<String[]> t = AdbExposure.targets(ifs);
        assertEquals(AdbExposure.MAX_ADDRESSES, t.size());
        assertEquals("2001:db8::1", t.get(7)[1]);
    }

    @Test
    public void ipv6IsInTheMapAndTheSignatureOnlyWhenThereIsOne() {
        List<AdbExposure.Iface> plain = Arrays.asList(new AdbExposure.Iface("eth0", true, Arrays.asList("192.0.2.10")));
        List<AdbExposure.Iface> dual = Arrays.asList(new AdbExposure.Iface("eth0", true, Arrays.asList("192.0.2.10"),
                Arrays.asList("2001:db8::10")));
        AdbExposure.Report a = new AdbExposure.Report(1000, "key", Arrays.asList(), plain, facts());
        AdbExposure.Report b = new AdbExposure.Report(1000, "key", Arrays.asList(), dual, facts());
        String jsonA = AdbExposure.toJson(AdbExposure.toMap(a));
        String jsonB = AdbExposure.toJson(AdbExposure.toMap(b));
        assertFalse(jsonA.contains("ipv6"));
        assertTrue(jsonB.contains("\"ipv6\":[\"2001:db8::10\"]"));
        assertFalse(AdbExposure.signature(a).equals(AdbExposure.signature(b)));
    }

    @Test
    public void usableIpv6() {
        assertTrue(AdbExposure.usableIpv6("2001:db8::1"));
        assertTrue(AdbExposure.usableIpv6("fc00::1"));
        assertFalse(AdbExposure.usableIpv6("fe80::1"));
        assertFalse(AdbExposure.usableIpv6("febf::1"));
        assertFalse(AdbExposure.usableIpv6("::1"));
        assertFalse(AdbExposure.usableIpv6("::"));
        assertFalse(AdbExposure.usableIpv6("192.0.2.1"));
        assertFalse(AdbExposure.usableIpv6(null));
        assertFalse(AdbExposure.usableIpv6(""));
        assertFalse(AdbExposure.usableIpv6("2001:db8::1%wlan0"));
    }
}
