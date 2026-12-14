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
    public void aBackwardHeaderDoesNotMoveTheAnchorEvenByASecondAtATime() {
        long[] mono = {0};
        ServerClock c = new ServerClock(() -> mono[0], () -> 0);
        c.observeDateHeader(Y2021_HOUR_LATER);
        for (int i = 0; i < 20; i++) {
            mono[0] += 10_000;
            // each answer claims the time of the previous one: the clock still moves forward by real elapsed time
            c.observeDateHeader("Fri, 01 Jan 2021 01:00:0" + (i % 9) + " GMT");
        }
        assertEquals(T2021 + 3600 + 200, c.nowSeconds());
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
}
