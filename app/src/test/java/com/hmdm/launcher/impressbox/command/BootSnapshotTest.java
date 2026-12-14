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
import static org.junit.Assert.assertNull;

import com.hmdm.launcher.impressbox.adb.HmdmContactStore;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

public class BootSnapshotTest {

    private static final long WALL = 1_800_000_000_000L;
    private static final long H = 3_600_000L;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void wallClockStepInsideOneBootIsNotABootWhenBothCountsAreKnown() {
        // marker: boot 41, up 10 min. Later the first NTP sync steps the wall clock by +2 h; uptime only grew.
        BootSnapshot now = new BootSnapshot(41, 700_000, WALL + 100_000 + 2 * H, null);
        assertNull(BootSnapshot.confirmedBy(41, 600_000, WALL, now));
    }

    @Test
    public void countAloneDecidesWhenBothAreKnown() {
        assertEquals("bootCount", BootSnapshot.confirmedBy(41, 600_000, WALL, new BootSnapshot(42, 900_000, WALL + 300_000, null)));
        // a new count wins even when uptime looks larger and the epoch looks equal
        assertEquals("bootCount", BootSnapshot.confirmedBy(41, 10_000, WALL, new BootSnapshot(42, 20_000, WALL + 10_000, null)));
        // the same count with a smaller uptime is not a reboot by count: the count decides
        assertNull(BootSnapshot.confirmedBy(41, 600_000, WALL, new BootSnapshot(41, 5_000, WALL + 1_000, null)));
    }

    @Test
    public void uptimeAndEpochAreUsedOnlyWhenACountIsMissing() {
        assertEquals("uptime", BootSnapshot.confirmedBy(-1, 600_000, WALL, new BootSnapshot(-1, 40_000, WALL + 90_000, null)));
        assertEquals("uptime", BootSnapshot.confirmedBy(41, 600_000, WALL, new BootSnapshot(-1, 40_000, WALL + 90_000, null)));
        assertEquals("bootEpoch", BootSnapshot.confirmedBy(-1, 20_000, WALL, new BootSnapshot(41, 500_000, WALL + 800_000, null)));
        assertNull(BootSnapshot.confirmedBy(-1, 600_000, WALL, new BootSnapshot(-1, 620_500, WALL + 20_000, null)));
    }

    @Test
    public void silenceDoesNotRestartWhenTheWallClockStepsInsideOneBoot() {
        HmdmContactStore store = new HmdmContactStore(new File(tmp.getRoot(), "contact.txt"));
        store.touch(new BootSnapshot(7, 6 * H, WALL + 6 * H, null)); // HMDM answered after 6 h of uptime
        // 5 min later the wall clock stepped by +2 h (uptime did not)
        BootSnapshot later = new BootSnapshot(7, 6 * H + 300_000, WALL + 6 * H + 300_000 + 2 * H, null);
        assertEquals(300_000, store.silenceMs(later));
        // a new boot counts silence from the start of that boot
        assertEquals(40_000, store.silenceMs(new BootSnapshot(8, 40_000, WALL + 8 * H, null)));
    }
}
