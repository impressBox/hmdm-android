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
package com.hmdm.launcher.impressbox.adb.fence;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;

public class FenceSettingsTest {

    @Test
    public void defaultsAreOffNoneAndTheStaffNet() {
        FenceSettings s = FenceSettings.defaults();
        assertEquals(FenceMode.OFF, s.mode);
        assertEquals(RootRoute.NONE, s.route);
        assertEquals("10.67.0.0/24", s.vpnNet);
        assertEquals(0, s.denySrc.size());
    }

    @Test
    public void firewallValues() {
        assertEquals(FenceMode.OFF, FenceMode.parse(null));
        assertEquals(FenceMode.OFF, FenceMode.parse(""));
        assertEquals(FenceMode.OFF, FenceMode.parse("observe"));
        assertEquals(FenceMode.OFF, FenceMode.parse("true"));
        assertEquals(FenceMode.WATCH, FenceMode.parse(" Watch "));
        assertEquals(FenceMode.ON, FenceMode.parse("ON"));
        assertEquals(FenceMode.OFF, FenceMode.parse("off"));
    }

    @Test
    public void rootRouteValues() {
        assertEquals(RootRoute.NONE, RootRoute.parse(null));
        assertEquals(RootRoute.NONE, RootRoute.parse("other"));
        assertEquals(RootRoute.NONE, RootRoute.parse("root"));
        assertEquals(RootRoute.SU, RootRoute.parse("su"));
        assertEquals(RootRoute.SU, RootRoute.parse(" SU "));
        assertEquals(RootRoute.ADBD_ROOT, RootRoute.parse("adbd_root"));
        assertEquals(RootRoute.NONE, RootRoute.parse("none"));
    }

    @Test
    public void vpnNetIsNormalizedOrFallsBackToTheDefault() {
        assertEquals("10.8.0.0/16", FenceSettings.parse(null, null, "10.8.3.4/16", null).vpnNet);
        assertEquals("192.0.2.5/32", FenceSettings.parse(null, null, "192.0.2.5/32", null).vpnNet);
        for (String bad : new String[]{"", "10.67.0.0", "10.67.0.0/", "10.67.0.0/33", "0.0.0.0/0", "10.0.0.0/4",
                "10.67.0/24", "10.67.0.256/24", "10.067.0.0/24", "10.67.0.0/24; reboot", "::1/64", "a.b.c.d/24"}) {
            assertEquals(bad, "10.67.0.0/24", FenceSettings.parse(null, null, bad, null).vpnNet);
        }
    }

    @Test
    public void denySourceListKeepsValidAddressesOnly() {
        FenceSettings s = FenceSettings.parse("on", "su", null, "192.0.2.9, nonsense; 192.0.2.9 198.51.100.7,300.1.1.1");
        assertEquals(Arrays.asList("192.0.2.9", "198.51.100.7"), s.denySrc);
        assertEquals(4, FenceSettings.parse(null, null, null, "1.1.1.1,1.1.1.2,1.1.1.3,1.1.1.4,1.1.1.5").denySrc.size());
        assertEquals(0, FenceSettings.parse(null, null, null, "").denySrc.size());
    }

    @Test
    public void addressAndCidrHelpers() {
        assertEquals("192.0.2.1", FenceSettings.normalizeAddress(" 192.0.2.1 "));
        assertNull(FenceSettings.normalizeAddress("192.0.2"));
        assertNull(FenceSettings.normalizeAddress("192.0.2.1.5"));
        assertNull(FenceSettings.normalizeAddress("192.0.2.-1"));
        assertNull(FenceSettings.normalizeAddress(null));
        assertNull(FenceSettings.normalizeCidr(null));
    }

    @Test
    public void anUnknownFirewallValueIsFlaggedNotFoldedIntoOff() {
        for (String v : new String[]{"observe", "true", "yes please", "1", "onn"}) {
            FenceSettings s = FenceSettings.parse(v, "su", null, null);
            assertEquals(v, FenceMode.OFF, s.mode);
            assertTrue(v, s.badSetting);
        }
        for (String v : new String[]{null, "", "  ", "off", "OFF", "watch", " On "}) {
            assertFalse(String.valueOf(v), FenceSettings.parse(v, null, null, null).badSetting);
        }
        assertFalse(FenceSettings.defaults().badSetting);
    }
}
