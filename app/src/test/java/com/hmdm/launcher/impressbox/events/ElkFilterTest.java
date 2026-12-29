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
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ElkFilterTest {

    @Test
    public void impressboxInfoAndAboveAlwaysGoOut() {
        for (int level : new int[]{ElkFilter.ERROR, ElkFilter.WARN, ElkFilter.INFO}) {
            assertTrue(ElkFilter.accept(level, true, false));
        }
    }

    @Test
    public void upstreamInfoStaysOutButWarnGoesOut() {
        assertFalse(ElkFilter.accept(ElkFilter.INFO, false, false));
        assertTrue(ElkFilter.accept(ElkFilter.WARN, false, false));
        assertTrue(ElkFilter.accept(ElkFilter.ERROR, false, false));
    }

    @Test
    public void debugOnlyWhileElkDebugIsOn() {
        assertFalse(ElkFilter.accept(ElkFilter.DEBUG, true, false));
        assertFalse(ElkFilter.accept(ElkFilter.VERBOSE, true, false));
        assertTrue(ElkFilter.accept(ElkFilter.DEBUG, true, true));
        assertTrue(ElkFilter.accept(ElkFilter.VERBOSE, false, true));
    }

    @Test
    public void onlyInfoNeedsTheCaller() {
        assertTrue(ElkFilter.needsCaller(ElkFilter.INFO));
        assertFalse(ElkFilter.needsCaller(ElkFilter.WARN));
        assertFalse(ElkFilter.needsCaller(ElkFilter.DEBUG));
    }

    @Test
    public void callerClasses() {
        assertTrue(ElkFilter.isImpressboxClass("com.hmdm.launcher.impressbox.vpn.VpnKeeper"));
        assertTrue(ElkFilter.isImpressboxClass("com.hmdm.launcher.impressbox.KioskExitCode"));
        assertFalse(ElkFilter.isImpressboxClass("com.hmdm.launcher.helper.ConfigUpdater"));
        assertFalse(ElkFilter.isImpressboxClass("com.hmdm.launcher.impressboxlike.X"));
        assertFalse(ElkFilter.isImpressboxClass(null));
    }

    @Test
    public void severities() {
        assertEquals("error", ElkFilter.severity(ElkFilter.ERROR));
        assertEquals("warn", ElkFilter.severity(ElkFilter.WARN));
        assertEquals("info", ElkFilter.severity(ElkFilter.INFO));
        assertEquals("debug", ElkFilter.severity(ElkFilter.DEBUG));
        assertEquals("debug", ElkFilter.severity(ElkFilter.VERBOSE));
    }

    @Test
    public void settingValues() {
        assertTrue(ElkFilter.setting(null, true));
        assertFalse(ElkFilter.setting(null, false));
        assertTrue(ElkFilter.setting("", true));
        assertFalse(ElkFilter.setting("false", true));
        assertFalse(ElkFilter.setting("OFF", true));
        assertFalse(ElkFilter.setting("0", true));
        assertTrue(ElkFilter.setting("true", false));
        assertTrue(ElkFilter.setting(" On ", false));
        assertTrue(ElkFilter.setting("banana", true));
        assertFalse(ElkFilter.setting("banana", false));
    }
}
