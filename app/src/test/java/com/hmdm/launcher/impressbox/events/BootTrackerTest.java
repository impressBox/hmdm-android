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
package com.hmdm.launcher.impressbox.events;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BootTrackerTest {

    private static final long BUILD = 1_700_000_000_000L; // wall clock below this = not set yet
    private static final long NOW = 1_797_235_200_000L;

    private static BootTracker.Facts facts(long count, long elapsed, long wall, String version) {
        return new BootTracker.Facts(count, elapsed, wall, version);
    }

    private static BootTracker.Result look(BootTracker.Marker stored, BootTracker.Facts f, boolean number) {
        return BootTracker.decide(stored, f, BUILD, number);
    }

    @Test
    public void firstLookIsABootAndEmitsOnce() {
        BootTracker.Result r = look(null, facts(212, 40_000, NOW, "6.39"), true);
        assertTrue(r.newBoot);
        assertTrue(r.emit);
        assertNull(r.previousVersion);
        assertNull("no earlier look", r.lastSeenTs);
        assertEquals(Long.valueOf(NOW - 40_000), r.bootEpochMs);
        BootTracker.Result again = look(r.marker, facts(212, 90_000, NOW + 50_000, "6.39"), true);
        assertFalse(again.newBoot);
        assertFalse("sent once per boot", again.emit);
    }

    @Test
    public void bootCountDecidesWhenBothHaveIt() {
        BootTracker.Result a = look(null, facts(5, 1000, NOW, "6.39"), true);
        BootTracker.Result same = look(a.marker, facts(5, 99_000_000, NOW + 99_000_000, "6.39"), true);
        assertFalse(same.newBoot);
        BootTracker.Result next = look(same.marker, facts(6, 30_000, NOW + 100_000_000, "6.39"), true);
        assertTrue(next.newBoot);
        assertTrue(next.emit);
        assertEquals("last look before this boot", Long.valueOf(NOW + 99_000_000), next.lastSeenTs);
    }

    @Test
    public void withoutCountUptimeGoingBackIsANewBootEvenWithWrongClock() {
        // no battery clock: the wall clock is 1970-ish at boot, then jumps when time is set
        BootTracker.Result a = look(null, facts(-1, 20_000, 5_000_000L, "6.39"), true);
        assertTrue(a.emit);
        assertNull("clock not set", a.bootEpochMs);
        BootTracker.Result later = look(a.marker, facts(-1, 600_000, NOW, "6.39"), true);
        assertFalse("clock step is not a reboot", later.newBoot);
        assertFalse(later.emit);
        BootTracker.Result reboot = look(later.marker, facts(-1, 25_000, 6_000_000L, "6.39"), true);
        assertTrue(reboot.newBoot);
        assertTrue(reboot.emit);
        assertNull("last look had a set clock but it is shown as seen", reboot.bootEpochMs);
        assertEquals(Long.valueOf(NOW), reboot.lastSeenTs);
    }

    @Test
    public void withoutCountEpochMoveIsANewBootOnlyWhenBothClocksAreValid() {
        BootTracker.Result a = look(null, facts(-1, 100_000, NOW, "6.39"), true);
        // the uptime kept growing but the boot epoch moved 10 minutes: another boot we did not see start
        BootTracker.Result b = look(a.marker, facts(-1, 700_000, NOW + 1_300_000, "6.39"), true);
        assertTrue(b.newBoot);
        BootTracker.Result smallDrift = look(a.marker, facts(-1, 700_000, NOW + 640_000, "6.39"), true);
        assertFalse("30 s of clock drift is the same boot", look(a.marker, facts(-1, 200_000, NOW + 130_000, "6.39"),
                true).newBoot);
        assertFalse(smallDrift.newBoot);
    }

    @Test
    public void eventWaitsForTheDeviceNumber() {
        BootTracker.Result noNumber = look(null, facts(1, 10_000, NOW, "6.39"), false);
        assertTrue(noNumber.newBoot);
        assertFalse(noNumber.emit);
        assertFalse(noNumber.marker.reported);
        BootTracker.Result known = look(noNumber.marker, facts(1, 80_000, NOW + 70_000, "6.39"), true);
        assertFalse(known.newBoot);
        assertTrue("sent when the number is known", known.emit);
        assertTrue(known.marker.reported);
        assertFalse(look(known.marker, facts(1, 90_000, NOW + 80_000, "6.39"), true).emit);
    }

    @Test
    public void previousVersionIsReportedOnceAfterAnUpdate() {
        BootTracker.Result a = look(null, facts(1, 10_000, NOW, "6.38"), true);
        BootTracker.Result updated = look(a.marker, facts(2, 10_000, NOW + 1_000_000, "6.39"), false);
        assertTrue(updated.newBoot);
        assertFalse(updated.emit);
        assertEquals("kept until sent", "6.38", updated.marker.previousVersion);
        BootTracker.Result sent = look(updated.marker, facts(2, 40_000, NOW + 1_030_000, "6.39"), true);
        assertEquals("6.38", sent.previousVersion);
        assertEquals("", sent.marker.previousVersion);
        BootTracker.Result next = look(sent.marker, facts(3, 10_000, NOW + 2_000_000, "6.39"), true);
        assertNull(next.previousVersion);
    }

    @Test
    public void clockSetLaterGivesTheEpochToThePendingEvent() {
        BootTracker.Result a = look(null, facts(-1, 20_000, 5_000_000L, "6.39"), false);
        assertFalse(a.marker.epochValid);
        BootTracker.Result b = look(a.marker, facts(-1, 300_000, NOW, "6.39"), true);
        assertTrue(b.emit);
        assertEquals(Long.valueOf(NOW - 300_000), b.bootEpochMs);
    }

    @Test
    public void markerRoundTripsAndDamagedTextIsNoMarker() {
        BootTracker.Result a = look(null, facts(9, 1234, NOW, "6.39"), false);
        BootTracker.Marker m = BootTracker.Marker.parse(a.marker.serialize());
        assertNotNull(m);
        assertEquals(a.marker.serialize(), m.serialize());
        assertNull(BootTracker.Marker.parse(null));
        assertNull(BootTracker.Marker.parse(""));
        assertNull(BootTracker.Marker.parse("garbage"));
        assertNull(BootTracker.Marker.parse("v=1\nbootCount=x\n"));
        assertNull(BootTracker.Marker.parse("v=2\nbootCount=1\nlastElapsedMs=1\nlastWallMs=1\nbootEpochMs=1\n"));
        // a damaged file means the next look is a boot: at worst one extra event
        assertTrue(look(BootTracker.Marker.parse("garbage"), facts(1, 1, NOW, "6"), true).newBoot);
    }
}
