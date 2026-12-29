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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RebootGateTest {

    @Test
    public void goesAfterTwoMinutesOfPlayback() {
        assertTrue(RebootGate.check(true, 120_000, false).go());
        assertTrue(RebootGate.check(true, 3_600_000, false).go());
    }

    @Test
    public void refusesARunningPlayerStartedLessThanTwoMinutesAgo() {
        RebootGate.Verdict v = RebootGate.check(true, 119_999, false);
        assertFalse(v.go());
        assertEquals(RebootGate.Kind.REFUSED, v.kind);
        assertTrue(v.message.contains("119 s"));
        assertTrue(v.message.contains("120 s"));
        assertEquals(RebootGate.Kind.REFUSED, RebootGate.check(true, 0, false).kind);
    }

    @Test
    public void aPlayerThatIsNotRunningNeverBlocks() {
        assertTrue(RebootGate.check(false, 0, false).go());
        assertTrue(RebootGate.check(false, 5_000, false).go());
    }

    @Test
    public void refusesWhileARebootWaits() {
        RebootGate.Verdict v = RebootGate.check(false, 999_999, true);
        assertEquals(RebootGate.Kind.REFUSED, v.kind);
        assertTrue(v.message.contains("already"));
        assertTrue(RebootGate.check(true, 0, true).message.contains("already"));
    }
}
