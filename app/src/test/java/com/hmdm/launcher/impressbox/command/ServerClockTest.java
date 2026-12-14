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

import org.junit.Test;

public class ServerClockTest {

    @Test
    public void parsesKnownInstants() {
        assertEquals(1_609_459_200L, ServerClock.parseHttpDate("Fri, 01 Jan 2021 00:00:00 GMT"));
        assertEquals(1_609_459_200L, ServerClock.parseHttpDate("  Fri, 01 Jan 2021 00:00:00 GMT "));
    }

    @Test
    public void rejectsWhatIsNotAnHttpDateOrNotPlausible() {
        assertEquals(-1, ServerClock.parseHttpDate(null));
        assertEquals(-1, ServerClock.parseHttpDate(""));
        assertEquals(-1, ServerClock.parseHttpDate("yesterday"));
        assertEquals(-1, ServerClock.parseHttpDate("2026-12-15T08:12:31Z"));
        assertEquals(-1, ServerClock.parseHttpDate("Thu, 01 Jan 1970 00:00:00 GMT"));
        assertEquals(-1, ServerClock.parseHttpDate("Mon, 01 Jan 2101 00:00:00 GMT"));
    }

    @Test
    public void usesTheDeviceClockUntilTheServerAnswers() {
        long[] mono = {5000};
        ServerClock c = new ServerClock(() -> mono[0], () -> 1_900_000_000_000L);
        assertFalse(c.hasServerTime());
        assertEquals(1_900_000_000L, c.nowSeconds());
    }

    @Test
    public void carriesTheServerTimeForwardWithTheMonotonicClock() {
        long[] mono = {5000};
        long[] device = {1_000_000_000_000L}; // a wrong device clock, years back
        ServerClock c = new ServerClock(() -> mono[0], () -> device[0]);
        c.observeDateHeader("Fri, 01 Jan 2021 00:00:00 GMT");
        assertTrue(c.hasServerTime());
        assertEquals(1_609_459_200L, c.nowSeconds());
        mono[0] += 90_000;
        device[0] += 5; // the device clock is not looked at any more
        assertEquals(1_609_459_290L, c.nowSeconds());
    }

    @Test
    public void aBadHeaderChangesNothing() {
        long[] mono = {0};
        ServerClock c = new ServerClock(() -> mono[0], () -> 1_900_000_000_000L);
        c.observeDateHeader("Fri, 01 Jan 2021 00:00:00 GMT");
        c.observeDateHeader("garbage");
        c.observeDateHeader(null);
        assertEquals(1_609_459_200L, c.nowSeconds());
    }

    @Test
    public void theLatestAnswerWins() {
        long[] mono = {0};
        ServerClock c = new ServerClock(() -> mono[0], () -> 0);
        c.observeDateHeader("Fri, 01 Jan 2021 00:00:00 GMT");
        mono[0] = 10_000;
        c.observeDateHeader("Fri, 01 Jan 2021 01:00:00 GMT");
        assertEquals(1_609_462_800L, c.nowSeconds());
    }

    // ---- monotonic server clock: a Date header cannot move time back ----

    private static final String Y2021 = "Fri, 01 Jan 2021 00:00:00 GMT";
    private static final String Y2021_HOUR_LATER = "Fri, 01 Jan 2021 01:00:00 GMT";
    private static final long T2021 = 1_609_459_200L;

    @org.junit.Rule
    public org.junit.rules.TemporaryFolder tmp = new org.junit.rules.TemporaryFolder();

    private java.io.File stateFile() {
        return new java.io.File(tmp.getRoot(), "server-clock.txt");
    }

    @Test
    public void aDateMovedBackIsIgnoredAndLoggedOnce() {
        long[] mono = {0};
        java.util.List<String> log = new java.util.ArrayList<>();
        ServerClock c = new ServerClock(() -> mono[0], () -> 0);
        c.attach(stateFile(), log::add);
        c.observeDateHeader(Y2021_HOUR_LATER);
        mono[0] = 30_000;
        c.observeDateHeader(Y2021);
        c.observeDateHeader("Thu, 31 Dec 2020 23:00:00 GMT");
        assertEquals(T2021 + 3600 + 30, c.nowSeconds());
        assertEquals(1, log.size());
    }

    @Test
    public void aSmallBackwardDateIsFollowedButNeverBelowTheSlewBound() {
        long[] mono = {0};
        ServerClock c = new ServerClock(() -> mono[0], () -> 0);
        c.observeDateHeader(Y2021_HOUR_LATER);
        mono[0] += 100_000; // clock: T+3700
        c.observeDateHeader("Fri, 01 Jan 2021 01:00:00 GMT"); // 100 s behind: followed
        assertEquals(T2021 + 3600, c.nowSeconds());
        // many small steps back cannot walk the clock further than the slew bound below its highest time
        for (int i = 0; i < 50; i++) {
            mono[0] += 1_000;
            c.observeDateHeader(String.format("Fri, 01 Jan 2021 00:%02d:00 GMT", 59 - Math.min(i, 30)));
        }
        assertTrue(c.nowSeconds() >= T2021 + 3700 - ServerClock.MAX_SLEW_BACK_SECONDS);
    }

    @Test
    public void theMaximumSurvivesARestartAndTheFirstDateAfterBootMustNotBeBelowIt() {
        long[] mono = {0};
        ServerClock first = new ServerClock(() -> mono[0], () -> 0);
        first.attach(stateFile(), s -> { });
        first.observeDateHeader(Y2021_HOUR_LATER);
        assertEquals(T2021 + 3600, first.persistedMaxSeconds());

        long[] mono2 = {7}; // a reboot: the monotonic clock starts over
        java.util.List<String> log = new java.util.ArrayList<>();
        ServerClock after = new ServerClock(() -> mono2[0], () -> 0);
        after.attach(stateFile(), log::add);
        assertEquals("no header yet: not below the stored maximum", T2021 + 3600, after.nowSeconds());
        after.observeDateHeader(Y2021);
        assertFalse(after.hasServerTime());
        assertEquals(T2021 + 3600, after.nowSeconds());
        assertEquals(1, log.size());
        after.observeDateHeader("Fri, 01 Jan 2021 01:10:00 GMT");
        assertEquals(T2021 + 4200, after.nowSeconds());
    }

    @Test
    public void aHeaderSeenBeforeTheStateFileWasReadIsCheckedWhenItIsRead() {
        long[] mono = {0};
        ServerClock first = new ServerClock(() -> mono[0], () -> 0);
        first.attach(stateFile(), s -> { });
        first.observeDateHeader(Y2021_HOUR_LATER);

        ServerClock after = new ServerClock(() -> mono[0], () -> 0);
        after.observeDateHeader(Y2021); // the first answer of the boot, before the attach
        assertTrue(after.hasServerTime());
        after.attach(stateFile(), s -> { });
        assertFalse("the anchor below the stored maximum is dropped", after.hasServerTime());
        assertEquals(T2021 + 3600, after.nowSeconds());
    }

    @Test
    public void theDeviceClockFallbackNeverGoesBelowTheStoredMaximum() {
        ServerClock first = new ServerClock(() -> 0, () -> 0);
        first.attach(stateFile(), s -> { });
        first.observeDateHeader(Y2021_HOUR_LATER);
        ServerClock after = new ServerClock(() -> 0, () -> 1_000_000_000_000L); // device clock in 2001
        after.attach(stateFile(), s -> { });
        assertEquals(T2021 + 3600, after.nowSeconds());
    }

    @Test
    public void theStateFileIsWrittenOnlyWhenTheMaximumAdvancedEnough() {
        long[] mono = {0};
        ServerClock c = new ServerClock(() -> mono[0], () -> 0);
        c.attach(stateFile(), s -> { });
        c.observeDateHeader(Y2021);
        assertEquals(T2021, c.persistedMaxSeconds());
        mono[0] = 100_000;
        c.observeDateHeader("Fri, 01 Jan 2021 00:01:40 GMT");
        assertEquals(T2021, c.persistedMaxSeconds());
        mono[0] = 400_000;
        c.observeDateHeader("Fri, 01 Jan 2021 00:06:40 GMT");
        assertEquals(T2021 + 400, c.persistedMaxSeconds());
    }

    @Test
    public void aDateFarAheadOfAPlausibleDeviceClockIsIgnored() {
        long device = (ServerClock.PLAUSIBLE_DEVICE_SECONDS + 1000) * 1000;
        ServerClock c = new ServerClock(() -> 0, () -> device);
        c.attach(stateFile(), s -> { });
        c.observeDateHeader("Thu, 01 Jan 2099 00:00:00 GMT");
        assertFalse(c.hasServerTime());
        assertEquals(0, c.persistedMaxSeconds());
        // the same header is believed when the device clock is itself implausible (a box without a battery clock)
        ServerClock noClock = new ServerClock(() -> 0, () -> 0);
        noClock.observeDateHeader("Thu, 01 Jan 2099 00:00:00 GMT");
        assertTrue(noClock.hasServerTime());
    }

    @Test
    public void aStateFileThatCannotBeWrittenKeepsTheClockRunning() throws Exception {
        java.io.File blocker = tmp.newFile("blocker");
        ServerClock c = new ServerClock(() -> 0, () -> 0);
        c.attach(new java.io.File(blocker, "clock.txt"), s -> { });
        c.observeDateHeader(Y2021);
        assertEquals(T2021, c.nowSeconds());
        assertEquals(0, c.persistedMaxSeconds());
    }

    // ---- N5: drift, HMDM clock jumps; N6: offline boot without a battery clock ----

    private static String httpDate(long epochSeconds) {
        return java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
                .format(java.time.Instant.ofEpochSecond(epochSeconds).atZone(java.time.ZoneOffset.UTC));
    }

    @Test
    public void aMonotonicClock100PpmFastStaysWithinTheSkewOver200Days() {
        long realStart = T2021;
        long[] realMillis = {0}; // true time since the start
        // elapsedRealtime is 100 ppm fast
        ServerClock c = new ServerClock(() -> (long) (realMillis[0] * 1.0001), () -> 0);
        long worst = 0;
        long end = 200L * 86400 * 1000;
        for (long t = 0; t <= end; t += 5 * 60 * 1000) { // a Date every five minutes
            realMillis[0] = t;
            c.observeDateHeader(httpDate(realStart + t / 1000));
            worst = Math.max(worst, Math.abs(c.nowSeconds() - (realStart + t / 1000)));
        }
        assertTrue("worst error " + worst + " s", worst <= 2);
        // three minutes after the last answer the clock is still right to the skew
        realMillis[0] += 3 * 60 * 1000;
        assertTrue(Math.abs(c.nowSeconds() - (realStart + realMillis[0] / 1000)) <= CommandVerifier.CLOCK_SKEW_SECONDS);
    }

    @Test
    public void anHmdmClockThatJumpsAMonthAheadIsRefusedAndItsFixIsNotStuck() {
        long[] mono = {0};
        ServerClock c = new ServerClock(() -> mono[0], () -> 0);
        c.attach(stateFile(), s -> { });
        c.observeDateHeader(Y2021);
        mono[0] += 10 * 60 * 1000;
        long before = c.nowSeconds();
        c.observeDateHeader(httpDate(T2021 + 600 + 30L * 86400)); // NTP fault: +30 days
        assertEquals(before, c.nowSeconds());
        assertEquals(T2021, c.persistedMaxSeconds());
        mono[0] += 60 * 1000;
        c.observeDateHeader(httpDate(T2021 + 660)); // the host clock is fixed
        assertEquals(T2021 + 660, c.nowSeconds());
        // a jump of less than a day is believed
        c.observeDateHeader(httpDate(T2021 + 660 + 3600));
        assertEquals(T2021 + 660 + 3600, c.nowSeconds());
    }

    @Test
    public void aBootWithoutAnyDateAdvancesTheFallbackWithTheMonotonicClock() {
        // a box without a battery clock: the device clock starts in 1970
        ServerClock first = new ServerClock(() -> 0, () -> 0);
        first.attach(stateFile(), s -> { });
        first.observeDateHeader(Y2021_HOUR_LATER);
        long stored = first.persistedMaxSeconds();

        long[] mono = {5_000}; // after the reboot, offline
        long[] device = {0};
        ServerClock boot = new ServerClock(() -> mono[0], () -> device[0]);
        boot.attach(stateFile(), s -> { });
        assertEquals(stored, boot.nowSeconds());
        mono[0] += 3L * 3600 * 1000;
        assertEquals(stored + 3 * 3600, boot.nowSeconds());
        device[0] += 3L * 3600 * 1000;
        assertEquals("the device clock never lowers it", stored + 3 * 3600, boot.nowSeconds());

        // LimitTracker windows roll and a reboot deadline passes with that clock
        LimitTracker limits = new LimitTracker(new java.io.File(tmp.getRoot(), "limits.txt"));
        mono[0] = 5_000;
        long t0 = boot.nowSeconds();
        assertEquals(0, limits.tryAcquire("restartPlayer", t0));
        assertTrue(limits.tryAcquire("restartPlayer", boot.nowSeconds()) > 0);
        mono[0] += 130_000;
        assertEquals(0, limits.tryAcquire("restartPlayer", boot.nowSeconds()));
        long deadline = boot.nowSeconds() + 600;
        mono[0] += 601_000;
        assertTrue(boot.nowSeconds() > deadline);
    }

    @Test
    public void theFirstDateAfterALongPowerOffIsBelievedWithoutABatteryClock() {
        ServerClock first = new ServerClock(() -> 0, () -> 0);
        first.attach(stateFile(), s -> { });
        first.observeDateHeader(Y2021);
        ServerClock boot = new ServerClock(() -> 0, () -> 0); // device clock in 1970
        boot.attach(stateFile(), s -> { });
        boot.observeDateHeader(httpDate(T2021 + 90L * 86400)); // off for three months
        assertTrue(boot.hasServerTime());
        assertEquals(T2021 + 90L * 86400, boot.nowSeconds());
        // from then on the day bound holds
        boot.observeDateHeader(httpDate(T2021 + 200L * 86400));
        assertEquals(T2021 + 90L * 86400, boot.nowSeconds());
    }

    @Test
    public void aSlewBackIsCoveredByTheLongerKeepOfSeenIds() {
        InMemorySeenIdStore ids = new InMemorySeenIdStore();
        long exp = T2021 + 3600 + 300;
        long edge = exp + CommandVerifier.CLOCK_SKEW_SECONDS + ServerClock.REPLAY_MARGIN_SECONDS;
        // the id is still known at the edge: a clock set back by the slew cannot make it valid again
        ids.add("id-a", exp - 600, exp, T2021 + 3600);
        assertEquals(SeenIdStore.Add.DUPLICATE, ids.add("id-a", exp - 600, exp, edge));
        assertTrue(edge - ServerClock.MAX_SLEW_BACK_SECONDS > exp + CommandVerifier.CLOCK_SKEW_SECONDS);
    }

    // ---- two copies of the stored maximum ----

    private java.io.File second() {
        return new java.io.File(new java.io.File(tmp.getRoot(), "second"), "server-clock.txt");
    }

    @Test
    public void theMaximumOfTheCopiesWinsAndAMissingCopyIsLoggedAndWritten() throws Exception {
        java.util.List<java.io.File> both = java.util.Arrays.asList(stateFile(), second());
        ServerClock first = new ServerClock(() -> 0, () -> 0);
        first.attach(both, s -> { }, true);
        first.observeDateHeader(Y2021_HOUR_LATER);
        assertTrue(second().isFile());

        assertTrue(stateFile().delete()); // the HMDM file list removed the primary copy
        java.util.List<String> log = new java.util.ArrayList<>();
        ServerClock after = new ServerClock(() -> 0, () -> 0);
        after.attach(both, log::add, true);
        assertEquals(T2021 + 3600, after.persistedMaxSeconds());
        assertEquals(1, log.size());
        assertTrue("written again", stateFile().isFile());
        after.observeDateHeader(Y2021);
        assertFalse("a replayed old Date is still refused", after.hasServerTime());

        // the other copy wins when it is the higher one
        java.nio.file.Files.write(stateFile().toPath(), Long.toString(T2021 + 7200).getBytes("UTF-8"));
        ServerClock third = new ServerClock(() -> 0, () -> 0);
        third.attach(both, s -> { }, true);
        assertEquals(T2021 + 7200, third.persistedMaxSeconds());
    }

    @Test
    public void bothCopiesGoneOnAnEnrolledDeviceIsLogged() {
        java.util.List<String> log = new java.util.ArrayList<>();
        ServerClock c = new ServerClock(() -> 0, () -> 0);
        c.attach(java.util.Arrays.asList(stateFile(), second()), log::add, true);
        assertEquals(1, log.size());
        java.util.List<String> fresh = new java.util.ArrayList<>();
        new ServerClock(() -> 0, () -> 0).attach(java.util.Arrays.asList(new java.io.File(tmp.getRoot(), "x.txt"),
                new java.io.File(tmp.getRoot(), "y.txt")), fresh::add, false);
        assertTrue("a device that never ran is not suspicious", fresh.isEmpty());
    }
}
