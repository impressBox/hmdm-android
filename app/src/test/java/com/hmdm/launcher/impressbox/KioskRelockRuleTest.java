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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class KioskRelockRuleTest {

    private static final String PLAYER = "com.impressplayer";
    private static final String LAUNCHER = "com.hmdm.launcher";
    private static final String SETTINGS = "com.android.tv.settings";

    @Test
    public void onByDefault() {
        assertTrue(KioskRelockRule.isEnabled(null));
        assertTrue(KioskRelockRule.isEnabled(""));
        assertTrue(KioskRelockRule.isEnabled("true"));
        assertTrue(KioskRelockRule.isEnabled(" on "));
    }

    @Test
    public void theLauncherSettingTurnsItOff() {
        for (String off : new String[]{"false", "FALSE", " off ", "0", "no"}) {
            assertFalse(off, KioskRelockRule.isEnabled(off));
        }
    }

    @Test
    public void kioskAppOpenedFromTheDesktopWhileSuspendedRelocks() {
        assertTrue(KioskRelockRule.relocksOnLaunch(true, true, PLAYER, PLAYER, LAUNCHER));
        // The configuration's main app may carry spaces
        assertTrue(KioskRelockRule.relocksOnLaunch(true, true, PLAYER, " " + PLAYER + " ", LAUNCHER));
    }

    @Test
    public void notSuspendedOpensTheAppAsUsual() {
        assertFalse(KioskRelockRule.relocksOnLaunch(false, true, PLAYER, PLAYER, LAUNCHER));
    }

    @Test
    public void switchedOffOpensTheAppAsUsual() {
        assertFalse(KioskRelockRule.relocksOnLaunch(true, false, PLAYER, PLAYER, LAUNCHER));
    }

    @Test
    public void otherAppsOpenAsUsual() {
        // A technician opening Settings from the desktop while kiosk mode is suspended
        assertFalse(KioskRelockRule.relocksOnLaunch(true, true, SETTINGS, PLAYER, LAUNCHER));
    }

    @Test
    public void noKioskAppOrTheLauncherAsKioskAppNeverRelocks() {
        assertFalse(KioskRelockRule.relocksOnLaunch(true, true, PLAYER, null, LAUNCHER));
        assertFalse(KioskRelockRule.relocksOnLaunch(true, true, PLAYER, "  ", LAUNCHER));
        assertFalse(KioskRelockRule.relocksOnLaunch(true, true, LAUNCHER, LAUNCHER, LAUNCHER));
        assertFalse(KioskRelockRule.relocksOnLaunch(true, true, null, PLAYER, LAUNCHER));
    }
}
