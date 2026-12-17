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

package com.hmdm.launcher.impressbox.command.player;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PlayerConfirmationTest {

    private static final int UNKNOWN = PlayerConfirmation.PID_UNKNOWN;
    private static final int NONE = PlayerConfirmation.PID_NOT_RUNNING;

    @Test
    public void startConfirmedByHealth() {
        PlayerConfirmation c = new PlayerConfirmation(false, UNKNOWN, 0, 60_000);
        assertEquals(PlayerConfirmation.State.WAITING, c.sample(1000, false, false, UNKNOWN));
        assertEquals(PlayerConfirmation.State.CONFIRMED, c.sample(2000, true, false, UNKNOWN));
        assertEquals("health", c.signal());
    }

    @Test
    public void startConfirmedByForegroundWhenHealthSilent() {
        PlayerConfirmation c = new PlayerConfirmation(false, UNKNOWN, 0, 60_000);
        assertEquals(PlayerConfirmation.State.CONFIRMED, c.sample(1000, false, true, UNKNOWN));
        assertEquals("foreground", c.signal());
    }

    @Test
    public void healthWinsWhenBothSignals() {
        PlayerConfirmation c = new PlayerConfirmation(false, UNKNOWN, 0, 60_000);
        c.sample(1000, true, true, UNKNOWN);
        assertEquals("health", c.signal());
    }

    @Test
    public void startTimesOutAtDeadline() {
        PlayerConfirmation c = new PlayerConfirmation(false, UNKNOWN, 0, 60_000);
        assertEquals(PlayerConfirmation.State.WAITING, c.sample(59_999, false, false, UNKNOWN));
        assertEquals(PlayerConfirmation.State.TIMED_OUT, c.sample(60_000, false, false, UNKNOWN));
        assertNull(c.signal());
    }

    @Test
    public void confirmationAtTheDeadlineStillCounts() {
        PlayerConfirmation c = new PlayerConfirmation(false, UNKNOWN, 0, 60_000);
        assertEquals(PlayerConfirmation.State.CONFIRMED, c.sample(60_000, true, false, UNKNOWN));
    }

    @Test
    public void restartIgnoresOldProcessWithSamePid() {
        PlayerConfirmation c = new PlayerConfirmation(true, 100, 0, 60_000);
        assertEquals(PlayerConfirmation.State.WAITING, c.sample(1000, true, true, 100));
        assertEquals(PlayerConfirmation.State.CONFIRMED, c.sample(5000, true, false, 200));
        assertEquals(200, c.pidAfter());
    }

    @Test
    public void restartWithUnknownPidsNeedsToSeeItDownFirst() {
        PlayerConfirmation c = new PlayerConfirmation(true, UNKNOWN, 0, 60_000);
        assertEquals(PlayerConfirmation.State.WAITING, c.sample(1000, true, true, UNKNOWN));
        assertEquals(PlayerConfirmation.State.WAITING, c.sample(2000, false, false, UNKNOWN));
        assertEquals(PlayerConfirmation.State.CONFIRMED, c.sample(9000, true, false, UNKNOWN));
    }

    @Test
    public void restartWithUnknownPidsAndNeverDownTimesOut() {
        PlayerConfirmation c = new PlayerConfirmation(true, UNKNOWN, 0, 10_000);
        c.sample(1000, true, true, UNKNOWN);
        assertEquals(PlayerConfirmation.State.TIMED_OUT, c.sample(10_000, true, true, UNKNOWN));
    }

    @Test
    public void restartOfAStoppedPlayerAcceptsAnyNewProcess() {
        PlayerConfirmation c = new PlayerConfirmation(true, NONE, 0, 60_000);
        assertEquals(PlayerConfirmation.State.CONFIRMED, c.sample(3000, true, false, 321));
    }

    @Test
    public void restartProcessUpButSilentIsNotConfirmed() {
        PlayerConfirmation c = new PlayerConfirmation(true, 100, 0, 5000);
        assertEquals(PlayerConfirmation.State.TIMED_OUT, c.sample(5000, false, false, 200));
    }

    @Test
    public void confirmedStaysConfirmed() {
        PlayerConfirmation c = new PlayerConfirmation(false, UNKNOWN, 0, 1000);
        c.sample(10, true, false, UNKNOWN);
        assertEquals(PlayerConfirmation.State.CONFIRMED, c.sample(5000, false, false, UNKNOWN));
    }
}
