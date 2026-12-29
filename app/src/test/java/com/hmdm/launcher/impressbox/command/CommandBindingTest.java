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
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The device binding (hardware serial next to the HMDM number), the monotonic server clock and the replay memory,
 * each tested as the server-side manipulation it has to withstand.
 */
public class CommandBindingTest {

    private static final String KID = "test-unit";
    private static final String DEV_A = "DEVICE-A";
    private static final String DEV_B = "DEVICE-B";
    private static final String SN_A = "SERIAL-AAA1";
    private static final String SN_B = "SERIAL-BBB2";
    private static final long T0 = 1_797_206_460L;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private KeyPair pair;
    private long now = T0;
    private final List<String> log = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        pair = TestSupport.newKeyPair();
    }

    private static String id(int i) {
        return String.format("%08x-0000-4000-8000-000000000000", i);
    }

    private CommandKeyRing ring() {
        return CommandKeyRing.forUnitTests(Collections.singletonMap(KID, pair.getPublic()));
    }

    private CommandVerifier verifier(String ownSerial, boolean requireSerial, SeenIdStore store,
                                     ServerTimeSource time) {
        return new CommandVerifier(ring(), time, store, () -> ownSerial, requireSerial, log::add);
    }

    private String env(String id, String device, String sn, long iat, long exp) throws Exception {
        String p = TestSupport.payload(id, device, "reboot", "{}", iat, exp);
        return TestSupport.sign(pair, KID, sn == null ? p : TestSupport.withSn(p, sn));
    }

    // ---- device binding ----

    @Test
    public void theServerRenamingTheDeviceDoesNotLetAnotherDevicesCommandRun() throws Exception {
        // the server hands device A the number of device B, then pushes the envelope that was signed for B
        CommandVerifier a = verifier(SN_A, true, new InMemorySeenIdStore(), () -> now);
        String forB = env(id(1), DEV_B, SN_B, now - 10, now + 500);
        VerifyResult r = a.verify(forB, DEV_B);
        assertEquals(r.toString(), CommandCode.WRONG_DEVICE, r.code);
        assertEquals(4, r.step);
        assertTrue(log.toString(), log.get(0).contains("another serial"));
    }

    @Test
    public void theRightSerialAndNumberRun() throws Exception {
        CommandVerifier a = verifier(SN_A, true, new InMemorySeenIdStore(), () -> now);
        assertTrue(a.verify(env(id(1), DEV_A, SN_A, now - 10, now + 500), DEV_A).accepted());
        assertTrue("case does not matter",
                a.verify(env(id(2), DEV_A, SN_A.toLowerCase(), now - 10, now + 500), DEV_A).accepted());
    }

    @Test
    public void aServerThatStripsTheSerialIsRefusedOnReleaseBuilds() throws Exception {
        CommandVerifier a = verifier(SN_A, true, new InMemorySeenIdStore(), () -> now);
        VerifyResult r = a.verify(env(id(1), DEV_A, null, now - 10, now + 500), DEV_A);
        assertEquals(CommandCode.WRONG_DEVICE, r.code);
        assertEquals(4, r.step);
    }

    @Test
    public void aLabBuildAcceptsAnEnvelopeWithoutSerialButStillRefusesAnotherSerial() throws Exception {
        CommandVerifier a = verifier(SN_A, false, new InMemorySeenIdStore(), () -> now);
        assertTrue(a.verify(env(id(1), DEV_A, null, now - 10, now + 500), DEV_A).accepted());
        assertTrue(log.toString(), log.get(0).contains("lab build"));
        assertEquals(CommandCode.WRONG_DEVICE,
                a.verify(env(id(2), DEV_A, SN_B, now - 10, now + 500), DEV_A).code);
    }

    @Test
    public void aDeviceThatCannotReadItsSerialChecksTheNumberOnlyAndSaysSo() throws Exception {
        for (String own : new String[]{null, "", "unknown", "UNKNOWN", "  "}) {
            log.clear();
            CommandVerifier a = verifier(own, true, new InMemorySeenIdStore(), () -> now);
            assertTrue(String.valueOf(own), a.verify(env(id(1), DEV_A, null, now - 10, now + 500), DEV_A).accepted());
            assertTrue(a.verify(env(id(2), DEV_A, SN_B, now - 10, now + 500), DEV_A).accepted());
            assertEquals("logged once", 1, log.size());
        }
        // the number still binds
        CommandVerifier a = verifier(null, true, new InMemorySeenIdStore(), () -> now);
        assertEquals(CommandCode.WRONG_DEVICE, a.verify(env(id(3), DEV_B, SN_B, now - 10, now + 500), DEV_A).code);
    }

    @Test
    public void aSerialThatThrowsCountsAsUnknown() throws Exception {
        CommandVerifier a = new CommandVerifier(ring(), () -> now, new InMemorySeenIdStore(), () -> {
            throw new SecurityException("no permission");
        }, true, log::add);
        assertTrue(a.verify(env(id(1), DEV_A, SN_A, now - 10, now + 500), DEV_A).accepted());
    }

    @Test
    public void aMalformedSerialInTheEnvelopeIsBadArgument() throws Exception {
        CommandVerifier a = verifier(SN_A, true, new InMemorySeenIdStore(), () -> now);
        for (String sn : new String[]{"has space", "", new String(new char[65]).replace('\0', 'x')}) {
            String p = TestSupport.withSn(TestSupport.payload(id(1), DEV_A, "reboot", "{}", now - 10, now + 500), sn);
            VerifyResult r = a.verify(TestSupport.sign(pair, KID, p), DEV_A);
            assertEquals(sn, CommandCode.BAD_ARGUMENT, r.code);
            assertEquals(3, r.step);
        }
        String notText = TestSupport.payload(id(1), DEV_A, "reboot", "{}", now - 10, now + 500)
                .replace(",\"v\":1}", ",\"sn\":12,\"v\":1}");
        assertEquals(CommandCode.BAD_ARGUMENT, a.verify(TestSupport.sign(pair, KID, notText), DEV_A).code);
    }

    // ---- range of iat and exp ----

    @Test
    public void iatNearLongMinValueIsRefusedBeforeAnySubtraction() throws Exception {
        InMemorySeenIdStore store = new InMemorySeenIdStore();
        CommandVerifier v = verifier(null, false, store, () -> now);
        long[][] pairs = {
                {Long.MIN_VALUE, 0}, {Long.MIN_VALUE, Long.MAX_VALUE}, {Long.MIN_VALUE + 1, Long.MAX_VALUE},
                {Long.MIN_VALUE, Long.MIN_VALUE + 3600}, {Long.MIN_VALUE + 7, 100},
                {ServerClock.MIN_SECONDS - 1, ServerClock.MIN_SECONDS + 100},
                {T0 - 10, ServerClock.MAX_SECONDS}, {ServerClock.MAX_SECONDS - 10, ServerClock.MAX_SECONDS + 10}};
        for (long[] p : pairs) {
            VerifyResult r = v.verify(env(id(1), DEV_A, null, p[0], p[1]), DEV_A);
            assertEquals(p[0] + ".." + p[1] + " " + r, CommandCode.BAD_ARGUMENT, r.code);
            assertEquals(3, r.step);
        }
        assertEquals(0, store.size());
    }

    // ---- monotonic clock, replay memory ----

    @Test
    public void anOldEnvelopeAfterMoreThanFiveHundredNewerOnesIsStillRefusedEvenWithTheDateMovedBack()
            throws Exception {
        File seen = new File(tmp.getRoot(), "seen.txt");
        long start = T0;
        // the old envelope, valid for ten minutes
        String old = env(id(0), DEV_A, null, start - 10, start + 590);
        now = start;
        CommandVerifier v = verifier(null, false, new FileSeenIdStore(seen), () -> now);
        assertTrue(v.verify(old, DEV_A).accepted());
        // 600 newer commands, an hour later (the old one has long expired, its id may be forgotten)
        now = start + 4000;
        for (int i = 1; i <= 600; i++) {
            assertTrue("" + i, v.verify(env(id(i), DEV_A, null, now - 10, now + 500), DEV_A).accepted());
        }
        // the server moves the Date header back to the old envelope's validity: the clock source was told so
        now = start + 60;
        VerifyResult replay = v.verify(old, DEV_A);
        assertEquals(replay.toString(), CommandCode.EXPIRED, replay.code);
        assertEquals(5, replay.step);
        assertTrue(replay.message, replay.message.contains("older than the newest"));
        // the mark is on disk: a restart does not forget it
        CommandVerifier restarted = verifier(null, false, new FileSeenIdStore(seen), () -> now);
        assertEquals(CommandCode.EXPIRED, restarted.verify(old, DEV_A).code);
    }

    @Test
    public void theMarkAloneRefusesAnOldEnvelopeWhoseIdIsGone() throws Exception {
        File seen = new File(tmp.getRoot(), "seen.txt");
        FileSeenIdStore store = new FileSeenIdStore(seen);
        store.add(id(99), T0 + 5000, T0 + 5500, T0 + 5000); // newest accepted command
        long edge = T0 + 5000 - CommandVerifier.MAX_LIFETIME_SECONDS - 2 * CommandVerifier.CLOCK_SKEW_SECONDS;
        now = edge; // the clock is inside the old envelope's own window: only the mark can refuse it
        CommandVerifier v = verifier(null, false, store, () -> now);
        assertEquals("one second below the floor", CommandCode.EXPIRED,
                v.verify(env(id(1), DEV_A, null, edge - 1, edge + 500), DEV_A).code);
        assertTrue("at the floor", v.verify(env(id(2), DEV_A, null, edge, edge + 500), DEV_A).accepted());
    }

    @Test
    public void aLiveIdIsRememberedPastFiveHundredNewerOnes() throws Exception {
        InMemorySeenIdStore store = new InMemorySeenIdStore();
        CommandVerifier v = verifier(null, false, store, () -> now);
        String first = env(id(0), DEV_A, null, now - 10, now + 3000);
        assertTrue(v.verify(first, DEV_A).accepted());
        for (int i = 1; i <= 700; i++) {
            assertTrue(v.verify(env(id(i), DEV_A, null, now - 10, now + 500), DEV_A).accepted());
        }
        assertEquals(CommandCode.DUPLICATE, v.verify(first, DEV_A).code);
    }

    @Test
    public void aStateThatCannotBeWrittenIsFailedNotDuplicate() throws Exception {
        File blocker = tmp.newFile("blocker");
        CommandVerifier v = verifier(null, false, new FileSeenIdStore(new File(blocker, "seen.txt")), () -> now);
        VerifyResult r = v.verify(env(id(1), DEV_A, null, now - 10, now + 500), DEV_A);
        assertEquals(CommandCode.FAILED, r.code);
        assertEquals(6, r.step);
        assertEquals("state not writable", r.message);
    }

    @Test
    public void aStoreFullOfLiveIdsRefusesNewCommandsInsteadOfForgetting() throws Exception {
        InMemorySeenIdStore store = new InMemorySeenIdStore(3);
        CommandVerifier v = verifier(null, false, store, () -> now);
        for (int i = 1; i <= 3; i++) {
            assertTrue(v.verify(env(id(i), DEV_A, null, now - 10, now + 500), DEV_A).accepted());
        }
        VerifyResult full = v.verify(env(id(4), DEV_A, null, now - 10, now + 500), DEV_A);
        assertEquals(CommandCode.RATE_LIMITED, full.code);
        assertEquals(6, full.step);
        assertEquals(CommandCode.DUPLICATE, v.verify(env(id(1), DEV_A, null, now - 10, now + 500), DEV_A).code);
        // once the ids have expired by the clock there is room again
        now = T0 + 500 + InMemorySeenIdStore.KEEP_AFTER_EXPIRY_SECONDS + 1;
        assertTrue(v.verify(env(id(4), DEV_A, null, now - 10, now + 500), DEV_A).accepted());
    }

    @Test
    public void aMovedBackDateHeaderCannotRevive_anExpiredEnvelopeOrResetTheRateLimits() throws Exception {
        long[] mono = {0};
        ServerClock clock = new ServerClock(() -> mono[0], () -> 0);
        clock.attach(new File(tmp.getRoot(), "clock.txt"), log::add);
        clock.observeDateHeader("Fri, 01 Jan 2021 00:00:00 GMT");
        long base = clock.nowSeconds();
        CommandVerifier v = verifier(null, false, new FileSeenIdStore(new File(tmp.getRoot(), "seen.txt")), clock);
        LimitTracker limits = new LimitTracker(new File(tmp.getRoot(), "limits.txt"));

        String early = env(id(1), DEV_A, null, base - 10, base + 590);
        assertTrue(v.verify(early, DEV_A).accepted());
        for (int i = 0; i < 3; i++) { // reboot: 3 per day
            mono[0] += 60_000;
            assertEquals(0, limits.tryAcquire("reboot", clock.nowSeconds()));
        }
        mono[0] += 2L * 3600 * 1000;
        long later = clock.nowSeconds();
        assertTrue(later > base + 7000);
        assertTrue(limits.tryAcquire("reboot", later) > 0);

        // the server now claims it is a day earlier: ignored, time keeps running forward
        clock.observeDateHeader("Thu, 31 Dec 2020 00:00:00 GMT");
        clock.observeDateHeader("Fri, 01 Jan 2021 00:00:05 GMT");
        assertTrue(clock.nowSeconds() >= later);
        assertEquals(CommandCode.EXPIRED, v.verify(env(id(2), DEV_A, null, base - 10, base + 590), DEV_A).code);
        assertTrue("the limit is still used up", limits.tryAcquire("reboot", clock.nowSeconds()) > 0);
        assertFalse(log.isEmpty());
    }
}
