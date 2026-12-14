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
package com.hmdm.launcher.impressbox.guard;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PluginCallerRuleTest {

    private static final String OWN = "com.hmdm.launcher";

    @Test
    public void aPluginMayUseItsOwnPackage() {
        assertTrue(PluginCallerRule.mayAccess("com.example.plugin", OWN, 10123, 10123));
    }

    @Test
    public void theLauncherPackageIsNeverAllowed() {
        assertFalse(PluginCallerRule.mayAccess(OWN, OWN, 10123, 10123));
        assertFalse(PluginCallerRule.mayAccess(OWN, OWN, 2000, 10001));
    }

    @Test
    public void aPackageOfAnotherUidIsRefused() {
        assertFalse(PluginCallerRule.mayAccess("com.example.other", OWN, 10123, 10124));
    }

    @Test
    public void anUnknownPackageOrCallerIsRefused() {
        assertFalse(PluginCallerRule.mayAccess("com.example.gone", OWN, 10123, PluginCallerRule.UID_UNKNOWN));
        assertFalse(PluginCallerRule.mayAccess("com.example.plugin", OWN, -1, -1));
        assertFalse(PluginCallerRule.mayAccess(null, OWN, 10123, 10123));
        assertFalse(PluginCallerRule.mayAccess("", OWN, 10123, 10123));
    }
}
