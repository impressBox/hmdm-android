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

package com.hmdm.launcher.impressbox.command;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.security.KeyPair;
import java.util.Collections;

/** One test per refusal code and per step, with envelopes signed by a key made in the test. */
public class CommandVerifierTest {

    private static final String KID = "test-unit";
    private static final String ID1 = "11111111-1111-4111-8111-111111111111";
    private static final String ID2 = "22222222-2222-4222-8222-222222222222";
    private static final String ID3 = "33333333-3333-4333-8333-333333333333";
    private static final long IAT = TestSupport.NOW - 60;
    private static final long EXP = TestSupport.NOW + 540;

    private KeyPair pair;
    private InMemorySeenIdStore store;
    private long now;
    private CommandVerifier verifier;

    @Before
    public void setUp() throws Exception {
        pair = TestSupport.newKeyPair();
        store = new InMemorySeenIdStore();
        now = TestSupport.NOW;
        verifier = new CommandVerifier(
                CommandKeyRing.forUnitTests(Collections.singletonMap(KID, pair.getPublic())), () -> now, store);
    }

    private VerifyResult run(String id, String cmd, String args) throws Exception {
        return verifier.verify(TestSupport.sign(pair, KID,
                TestSupport.payload(id, TestSupport.DEVICE, cmd, args, IAT, EXP)), TestSupport.DEVICE);
    }

    private void assertArgs(CommandCode expected, String cmd, String args) throws Exception {
        VerifyResult r = run("00000000-0000-4000-8000-" + String.format("%012d", Math.abs((cmd + args).hashCode())),
                cmd, args);
        assertEquals(cmd + " " + args + " -> " + r, expected, r.code);
    }

    @Test
    public void okCarriesTheCommand() throws Exception {
        VerifyResult r = run(ID1, "reboot", "{\"reason\":\"x\"}");
        assertTrue(r.toString(), r.accepted());
        assertEquals("reboot", r.command.cmd);
        assertEquals(ID1, r.command.id);
        assertEquals("test:unit", r.command.actor);
        assertEquals("x", r.command.args.get("reason").asText());
        assertEquals(KID, r.command.kid);
    }

    @Test
    public void badSignatureForGarbageAndForAWrongKey() throws Exception {
        assertEquals(CommandCode.BAD_SIGNATURE, verifier.verify("hello", TestSupport.DEVICE).code);
        assertEquals(CommandCode.BAD_SIGNATURE, verifier.verify(null, TestSupport.DEVICE).code);
        assertEquals(CommandCode.BAD_SIGNATURE, verifier.verify("ibc1.test-unit.e30.", TestSupport.DEVICE).code);
        assertEquals(CommandCode.BAD_SIGNATURE, verifier.verify("ibc1.test-unit.e30.AA=.x", TestSupport.DEVICE).code);
        KeyPair other = TestSupport.newKeyPair();
        String env = TestSupport.sign(other, KID,
                TestSupport.payload(ID1, TestSupport.DEVICE, "reboot", "{}", IAT, EXP));
        VerifyResult r = verifier.verify(env, TestSupport.DEVICE);
        assertEquals(CommandCode.BAD_SIGNATURE, r.code);
        assertEquals(2, r.step);
        String tooLong = "ibc1." + KID + "." + new String(new char[6000]).replace('\0', 'a') + ".AA";
        assertEquals(1, verifier.verify(tooLong, TestSupport.DEVICE).step);
    }

    @Test
    public void badSignatureLeavesTheStoreAlone() throws Exception {
        KeyPair other = TestSupport.newKeyPair();
        verifier.verify(TestSupport.sign(other, KID,
                TestSupport.payload(ID1, TestSupport.DEVICE, "reboot", "{}", IAT, EXP)), TestSupport.DEVICE);
        assertEquals(0, store.size());
    }

    @Test
    public void expiredBothWaysAndTheSkewEdges() throws Exception {
        now = EXP + 120;
        assertTrue(run(ID1, "reboot", "{}").accepted());
        now = EXP + 121;
        assertEquals(CommandCode.EXPIRED, run(ID2, "reboot", "{}").code);
        now = IAT - 120;
        assertTrue(run(ID3, "reboot", "{}").accepted());
        now = IAT - 121;
        assertEquals(CommandCode.EXPIRED, run("44444444-4444-4444-8444-444444444444", "reboot", "{}").code);
    }

    @Test
    public void expiryUsesTheSuppliedServerTime() throws Exception {
        // the device clock does not matter: only the source given to the verifier does
        now = EXP + 5000;
        assertEquals(CommandCode.EXPIRED, run(ID1, "reboot", "{}").code);
        now = TestSupport.NOW;
        assertTrue(run(ID2, "reboot", "{}").accepted());
    }

    @Test
    public void duplicateId() throws Exception {
        assertTrue(run(ID1, "reboot", "{}").accepted());
        VerifyResult r = run(ID1, "reboot", "{}");
        assertEquals(CommandCode.DUPLICATE, r.code);
        assertEquals(6, r.step);
    }

    @Test
    public void idIsStoredEvenWhenALaterStepRefuses() throws Exception {
        assertEquals(CommandCode.UNKNOWN_COMMAND, run(ID1, "formatDisk", "{}").code);
        assertEquals(CommandCode.DUPLICATE, run(ID1, "reboot", "{}").code);
        assertEquals(CommandCode.BAD_ARGUMENT, run(ID2, "adbSession", "{\"minutes\":999}").code);
        assertEquals(CommandCode.DUPLICATE, run(ID2, "adbSession", "{\"minutes\":5}").code);
    }

    @Test
    public void expiredAndWrongDeviceDoNotUseUpTheId() throws Exception {
        now = EXP + 1000;
        assertEquals(CommandCode.EXPIRED, run(ID1, "reboot", "{}").code);
        assertEquals(CommandCode.WRONG_DEVICE, verifier.verify(TestSupport.sign(pair, KID,
                TestSupport.payload(ID2, "OTHER", "reboot", "{}", IAT, EXP)), TestSupport.DEVICE).code);
        assertEquals(0, store.size());
    }

    @Test
    public void wrongDevice() throws Exception {
        VerifyResult r = verifier.verify(TestSupport.sign(pair, KID,
                TestSupport.payload(ID1, "TEST-DEVICE-0001", "reboot", "{}", IAT, EXP)), "TEST-DEVICE-0002");
        assertEquals(CommandCode.WRONG_DEVICE, r.code);
        assertEquals(4, r.step);
        // exact string comparison
        assertEquals(CommandCode.WRONG_DEVICE, verifier.verify(TestSupport.sign(pair, KID,
                TestSupport.payload(ID2, "test-device-0001", "reboot", "{}", IAT, EXP)), TestSupport.DEVICE).code);
        assertEquals(CommandCode.WRONG_DEVICE, verifier.verify(TestSupport.sign(pair, KID,
                TestSupport.payload(ID3, "TEST-DEVICE-0001", "reboot", "{}", IAT, EXP)), null).code);
    }

    @Test
    public void unknownCommand() throws Exception {
        VerifyResult r = run(ID1, "formatDisk", "{}");
        assertEquals(CommandCode.UNKNOWN_COMMAND, r.code);
        assertEquals(7, r.step);
        assertEquals(CommandCode.UNKNOWN_COMMAND, run(ID2, "Reboot", "{}").code);
    }

    @Test
    public void badArgumentInThePayload() throws Exception {
        String p = TestSupport.payload(ID1, TestSupport.DEVICE, "reboot", "{}", IAT, EXP);
        assertBad(p.replace("\"v\":1", "\"v\":2"));
        assertBad(p.replace("\"v\":1", "\"v\":\"1\""));
        assertBad(p.replace("\"v\":1", "\"v\":1.0"));
        assertBad(p.replace(ID1, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa".toUpperCase()));
        assertBad(p.replace(ID1, "not-a-uuid"));
        assertBad(p.replace("\"args\":{}", "\"args\":[]"));
        assertBad(p.replace("\"actor\":\"test:unit\",", ""));
        assertBad(p.replace("\"actor\":\"test:unit\"", "\"actor\":\"\""));
        assertBad(p.replace("\"exp\":" + EXP, "\"exp\":" + IAT));
        assertBad(p.replace("\"exp\":" + EXP, "\"exp\":" + (IAT + 3601)));
        assertBad(p.replace("\"iat\":" + IAT, "\"iat\":\"x\""));
        assertBad(p.substring(0, p.length() - 1) + ",\"extra\":1}");
        assertBad(p.substring(0, p.length() - 1) + ",\"v\":1}");
        assertBad("[]");
        assertBad("not json");
        assertBad(p + " {}");
        // exactly at the lifetime limit is fine
        assertTrue(verifier.verify(TestSupport.sign(pair, KID,
                p.replace("\"exp\":" + EXP, "\"exp\":" + (IAT + 3600))), TestSupport.DEVICE).accepted());
        // oversized payload
        String big = TestSupport.payload(ID2, TestSupport.DEVICE, "reboot",
                "{\"reason\":\"" + new String(new char[4200]).replace('\0', 'a') + "\"}", IAT, EXP);
        assertBad(big);
    }

    private void assertBad(String payloadJson) throws Exception {
        int before = store.size();
        VerifyResult r = verifier.verify(TestSupport.sign(pair, KID, payloadJson), TestSupport.DEVICE);
        assertEquals(payloadJson + " -> " + r, CommandCode.BAD_ARGUMENT, r.code);
        assertEquals(3, r.step);
        assertEquals(before, store.size());
    }

    @Test
    public void badArgumentsOfTheCommands() throws Exception {
        assertArgs(CommandCode.OK, "getStatus", "{}");
        assertArgs(CommandCode.BAD_ARGUMENT, "getStatus", "{\"x\":1}");
        assertArgs(CommandCode.OK, "reboot", "{}");
        assertArgs(CommandCode.BAD_ARGUMENT, "reboot", "{\"reason\":5}");
        assertArgs(CommandCode.BAD_ARGUMENT, "reboot", "{\"why\":\"x\"}");
        assertArgs(CommandCode.OK, "startPlayer", "{\"waitSeconds\":5}");
        assertArgs(CommandCode.BAD_ARGUMENT, "startPlayer", "{\"waitSeconds\":4}");
        assertArgs(CommandCode.BAD_ARGUMENT, "startPlayer", "{\"waitSeconds\":5.5}");
        assertArgs(CommandCode.OK, "restartPlayer", "{\"method\":\"forceStop\",\"waitSeconds\":120}");
        assertArgs(CommandCode.BAD_ARGUMENT, "restartPlayer", "{\"method\":\"rm\"}");
        assertArgs(CommandCode.OK, "adbSession", "{\"minutes\":0}");
        assertArgs(CommandCode.OK, "adbSession", "{\"minutes\":120}");
        assertArgs(CommandCode.BAD_ARGUMENT, "adbSession", "{\"minutes\":121}");
        assertArgs(CommandCode.BAD_ARGUMENT, "adbSession", "{\"minutes\":-1}");
        assertArgs(CommandCode.BAD_ARGUMENT, "adbSession", "{}");
        assertArgs(CommandCode.OK, "collectDiag", "{\"sections\":[\"status\",\"logcatAll\"],\"logcatLines\":100}");
        assertArgs(CommandCode.BAD_ARGUMENT, "collectDiag", "{\"sections\":[\"passwords\"]}");
        assertArgs(CommandCode.BAD_ARGUMENT, "collectDiag", "{\"logcatLines\":99}");
        assertArgs(CommandCode.OK, "exec", "{\"command\":\"ls\",\"timeoutSeconds\":120,\"asRoot\":true}");
        assertArgs(CommandCode.BAD_ARGUMENT, "exec", "{}");
        assertArgs(CommandCode.BAD_ARGUMENT, "exec", "{\"command\":\"\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "exec", "{\"command\":\"ls\",\"timeoutSeconds\":121}");
        assertArgs(CommandCode.BAD_ARGUMENT, "exec", "{\"command\":\"ls\",\"asRoot\":\"yes\"}");
        assertArgs(CommandCode.OK, "setSetting", "{\"namespace\":\"launcher\",\"key\":\"adb_mode\",\"value\":\"off\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setSetting", "{\"namespace\":\"root\",\"key\":\"a\",\"value\":\"b\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setSetting", "{\"namespace\":\"global\",\"key\":\"a\"}");
        assertArgs(CommandCode.OK, "setAutoTime", "{\"enabled\":false}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setAutoTime", "{\"enabled\":\"false\"}");
        assertArgs(CommandCode.OK, "setTime", "{\"epochMillis\":1797206460000}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setTime", "{\"epochMillis\":1000}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setTime", "{\"epochMillis\":4102444800001}");
        assertArgs(CommandCode.OK, "setTimeZone", "{\"zone\":\"Europe/Vilnius\"}");
        assertArgs(CommandCode.OK, "setTimeZone", "{\"zone\":\"auto\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setTimeZone", "{}");
        assertArgs(CommandCode.OK, "setSystemUpdatePolicy", "{\"type\":\"windowed\",\"windowStart\":60,\"windowEnd\":120}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setSystemUpdatePolicy", "{\"type\":\"windowed\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setSystemUpdatePolicy", "{\"type\":\"windowed\",\"windowStart\":1440,\"windowEnd\":1}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setSystemUpdatePolicy", "{\"type\":\"automatic\",\"windowStart\":1}");
        assertArgs(CommandCode.OK, "wifiAdd", "{\"ssid\":\"lab\",\"security\":\"wpa2-psk\",\"passphrase\":\"12345678\"}");
        assertArgs(CommandCode.OK, "wifiAdd", "{\"ssid\":\"lab\",\"security\":\"open\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "wifiAdd", "{\"ssid\":\"lab\",\"security\":\"wpa2-psk\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "wifiAdd", "{\"ssid\":\"lab\",\"security\":\"wpa2-psk\",\"passphrase\":\"short\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "wifiAdd", "{\"ssid\":\"lab\",\"security\":\"open\",\"passphrase\":\"12345678\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "wifiAdd", "{\"ssid\":\"" + new String(new char[33]).replace('\0', 'a')
                + "\",\"security\":\"open\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "wifiAdd", "{\"ssid\":\"lab\",\"security\":\"wep\"}");
        assertArgs(CommandCode.OK, "setProxy", "{\"mode\":\"none\"}");
        assertArgs(CommandCode.OK, "setProxy", "{\"mode\":\"manual\",\"host\":\"p.example\",\"port\":3128,\"exclusionList\":[\"a.b\"]}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setProxy", "{\"mode\":\"manual\",\"host\":\"p.example\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setProxy", "{\"mode\":\"manual\",\"host\":\"p.example\",\"port\":70000}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setProxy", "{\"mode\":\"none\",\"host\":\"p.example\"}");
        assertArgs(CommandCode.OK, "setProxy", "{\"mode\":\"pac\",\"pacUrl\":\"https://x/p.pac\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setProxy", "{\"mode\":\"pac\",\"pacUrl\":\"file:///p.pac\"}");
        assertArgs(CommandCode.OK, "setPrivateDns", "{\"mode\":\"hostname\",\"host\":\"dns.example\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setPrivateDns", "{\"mode\":\"hostname\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setPrivateDns", "{\"mode\":\"off\",\"host\":\"dns.example\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "setPrivateDns", "{\"mode\":\"off\",\"verifySeconds\":29}");
        assertArgs(CommandCode.OK, "ethernetSet", "{\"mode\":\"dhcp\"}");
        assertArgs(CommandCode.OK, "ethernetSet", "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,"
                + "\"gateway\":\"192.168.1.1\",\"dns\":[\"1.1.1.1\"],\"iface\":\"eth0\",\"verifySeconds\":60}");
        assertArgs(CommandCode.BAD_ARGUMENT, "ethernetSet", "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,"
                + "\"gateway\":\"192.168.1.1\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "ethernetSet", "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,"
                + "\"gateway\":\"192.168.1.1\",\"dns\":[]}");
        assertArgs(CommandCode.BAD_ARGUMENT, "ethernetSet", "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,"
                + "\"gateway\":\"192.168.1.1\",\"dns\":[\"1.1.1.1\",\"1.1.1.2\",\"1.1.1.3\",\"1.1.1.4\",\"1.1.1.5\"]}");
        assertArgs(CommandCode.BAD_ARGUMENT, "ethernetSet", "{\"mode\":\"dhcp\",\"address\":\"192.168.1.20\"}");
        assertArgs(CommandCode.BAD_ARGUMENT, "ethernetSet", "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":31,"
                + "\"gateway\":\"192.168.1.1\",\"dns\":[\"1.1.1.1\"]}");
        assertArgs(CommandCode.BAD_ARGUMENT, "ethernetSet", "{\"mode\":\"auto\"}");
    }

    @Test
    public void everyCommandOfTheContractHasArgumentRulesAndIsOpenToPush() throws Exception {
        for (java.util.Iterator<java.util.Map.Entry<String, com.fasterxml.jackson.databind.JsonNode>> it =
                     TestSupport.contract().get("commands").fields(); it.hasNext(); ) {
            java.util.Map.Entry<String, com.fasterxml.jackson.databind.JsonNode> e = it.next();
            boolean push = false;
            for (com.fasterxml.jackson.databind.JsonNode c : e.getValue().get("callers")) {
                push |= "push".equals(c.asText());
            }
            assertEquals(e.getKey(), push, CommandSpecs.isPushCommand(e.getKey()));
        }
        assertEquals(TestSupport.contract().get("commands").size(), 18);
        assertNull(CommandSpecs.check("getStatus", new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()));
    }

    @Test
    public void inMemoryStoreRefusesWhenFullOfLiveIdsAndForgetsOnlyExpiredOnes() {
        InMemorySeenIdStore small = new InMemorySeenIdStore(3);
        assertEquals(SeenIdStore.Add.ADDED, small.add("a", 1000, 1600, 1000));
        assertEquals(SeenIdStore.Add.DUPLICATE, small.add("a", 1000, 1600, 1000));
        small.add("b", 1000, 1600, 1000);
        small.add("c", 1000, 1600, 1000);
        assertEquals(SeenIdStore.Add.FULL, small.add("d", 1000, 1600, 1000));
        assertEquals(3, small.size());
        // still valid by the clock (exp + tolerance): nothing is forgotten
        assertEquals(SeenIdStore.Add.FULL, small.add("d", 1000, 1600, 1600 + InMemorySeenIdStore.KEEP_AFTER_EXPIRY_SECONDS));
        assertEquals(SeenIdStore.Add.DUPLICATE, small.add("a", 1000, 1600, 1600 + InMemorySeenIdStore.KEEP_AFTER_EXPIRY_SECONDS));
        assertEquals(SeenIdStore.Add.ADDED, small.add("d", 1000, 1600, 1600 + InMemorySeenIdStore.KEEP_AFTER_EXPIRY_SECONDS + 1));
        assertEquals(1, small.size());
        assertEquals(1000, InMemorySeenIdStore.DEFAULT_CAPACITY);
        assertNotNull(small.snapshot());
    }
}
