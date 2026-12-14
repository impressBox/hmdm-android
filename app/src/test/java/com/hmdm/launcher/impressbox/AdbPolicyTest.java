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
package com.hmdm.launcher.impressbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AdbPolicyTest {

    private static final long NOW = 1_000_000L;

    @Test
    public void absentOrUnknownValueIsKeep() {
        String[] values = {null, "", "  ", "bogus", "ON", "true", "keep_adb", "on-demand"};
        for (String v : values) {
            AdbPolicy.Decision d = AdbPolicy.decide(v, 0, NOW, false);
            assertEquals(String.valueOf(v), AdbPolicy.Mode.KEEP, d.mode);
            assertTrue(String.valueOf(v), d.adbOpen);
            assertFalse(String.valueOf(v), d.restrictDebugging);
        }
    }

    @Test
    public void keepIsTodaysBehaviourWhateverTheSession() {
        for (boolean boot : new boolean[] {false, true}) {
            AdbPolicy.Decision d = AdbPolicy.decide("keep", 0, NOW, boot);
            assertEquals(AdbPolicy.Mode.KEEP, d.mode);
            assertTrue(d.adbOpen);
            assertFalse(d.restrictDebugging);
            d = AdbPolicy.decide(" Keep ", NOW - 5, NOW, boot);
            assertTrue(d.adbOpen);
            assertFalse(d.restrictDebugging);
        }
    }

    @Test
    public void offClosesAdbAndReappliesRestriction() {
        for (boolean boot : new boolean[] {false, true}) {
            // a session never opens ADB in "off"
            AdbPolicy.Decision d = AdbPolicy.decide("off", NOW + 60_000, NOW, boot);
            assertEquals(AdbPolicy.Mode.OFF, d.mode);
            assertFalse(d.adbOpen);
            assertTrue(d.restrictDebugging);
        }
        assertEquals(AdbPolicy.Mode.OFF, AdbPolicy.decide(" OFF ", 0, NOW, false).mode);
    }

    @Test
    public void onDemandIsClosedWithoutSession() {
        AdbPolicy.Decision d = AdbPolicy.decide("on_demand", 0, NOW, false);
        assertEquals(AdbPolicy.Mode.ON_DEMAND, d.mode);
        assertFalse(d.adbOpen);
        assertTrue(d.restrictDebugging);
        assertEquals("no_session", d.reason);
        assertFalse(AdbPolicy.decide("on_demand", -1, NOW, false).adbOpen);
    }

    @Test
    public void onDemandOpensOnlyForAFutureExpiry() {
        AdbPolicy.Decision open = AdbPolicy.decide("on_demand", NOW + 1, NOW, false);
        assertTrue(open.adbOpen);
        assertFalse(open.restrictDebugging);
        assertEquals("session", open.reason);

        AdbPolicy.Decision atExpiry = AdbPolicy.decide("on_demand", NOW, NOW, false);
        assertFalse(atExpiry.adbOpen);
        assertTrue(atExpiry.restrictDebugging);
        assertEquals("session_expired", atExpiry.reason);

        assertFalse(AdbPolicy.decide("on_demand", NOW - 1, NOW, false).adbOpen);
    }

    @Test
    public void onDemandIsClosedAtBootEvenWithSession() {
        AdbPolicy.Decision d = AdbPolicy.decide("on_demand", NOW + 3_600_000, NOW, true);
        assertFalse(d.adbOpen);
        assertTrue(d.restrictDebugging);
        assertEquals("boot", d.reason);
    }

    @Test
    public void eventLineHasStablePrefixAndFields() {
        AdbPolicy.Decision d = AdbPolicy.decide("off", 0, NOW, false);
        assertEquals("adb_mode mode=off adb=closed reason=off restriction=on", AdbPolicy.formatEvent(d, null));
        assertEquals("adb_mode mode=off adb=closed reason=off restriction=on USB ADB off",
                AdbPolicy.formatEvent(d, " USB ADB off "));
        d = AdbPolicy.decide("on_demand", NOW + 5, NOW, false);
        assertEquals("adb_mode mode=on_demand adb=open reason=session restriction=off", AdbPolicy.formatEvent(d, ""));
    }

    @Test
    public void stateKeyChangesWithTheState() {
        String a = AdbPolicy.decide("on_demand", 0, NOW, false).stateKey();
        String b = AdbPolicy.decide("on_demand", NOW + 1, NOW, false).stateKey();
        assertFalse(a.equals(b));
        assertEquals(a, AdbPolicy.decide("on_demand", 0, NOW + 99, false).stateKey());
    }

    @Test
    public void deadManOpensOnDemandAlsoAtBootAndOverASessionThatEnded() {
        AdbPolicy.Decision d = AdbPolicy.decide("on_demand", 0, NOW, true, true);
        assertTrue(d.adbOpen);
        assertEquals("deadman", d.reason);
        assertFalse(d.restrictDebugging);
        assertTrue(AdbPolicy.decide("on_demand", NOW - 1, NOW, false, true).adbOpen);
        assertEquals("a session is not needed", "deadman", AdbPolicy.decide("on_demand", NOW + 5000, NOW, false, true).reason);
    }

    @Test
    public void deadManChangesNothingInKeepAndOffAndIsOffWhenNotRaised() {
        assertEquals("keep", AdbPolicy.decide("keep", 0, NOW, false, true).reason);
        assertEquals("off", AdbPolicy.decide("off", 0, NOW, false, true).reason);
        assertFalse(AdbPolicy.decide("off", 0, NOW, false, true).adbOpen);
        assertEquals("boot", AdbPolicy.decide("on_demand", NOW + 5000, NOW, true, false).reason);
        assertEquals("no_session", AdbPolicy.decide("on_demand", 0, NOW, false, false).reason);
    }

    @Test
    public void netguardRecordKeepsAdbOpenInOffAndOnDemandAlsoAtBoot() {
        AdbPolicy.Decision d = AdbPolicy.decide("on_demand", 0, NOW, true, false, true);
        assertTrue(d.adbOpen);
        assertEquals("netguard", d.reason);
        assertFalse(d.restrictDebugging);
        assertTrue(AdbPolicy.decide("off", 0, NOW, true, false, true).adbOpen);
        assertEquals("netguard", AdbPolicy.decide("off", 0, NOW, false, false, true).reason);
        assertEquals("keep", AdbPolicy.decide("keep", 0, NOW, true, false, true).reason);
    }

    @Test
    public void withoutANetguardRecordTheOldDecisionsHold() {
        assertEquals("boot", AdbPolicy.decide("on_demand", NOW + 5000, NOW, true, false, false).reason);
        assertEquals("off", AdbPolicy.decide("off", 0, NOW, false, false, false).reason);
    }
}
