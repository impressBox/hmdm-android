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

public class LocalPushRuleTest {

    @Test
    public void privilegedTypesAreRefused() {
        for (String t : new String[]{"runCommand", "deleteFile", "deleteDir", "purgeDir", "reboot", "impressbox.cmd"}) {
            assertFalse(t, LocalPushRule.isAllowedFromLocalCaller(t));
            assertFalse(t + " padded", LocalPushRule.isAllowedFromLocalCaller(" " + t + " "));
        }
    }

    @Test
    public void ordinaryAndPluginTypesStay() {
        assertTrue(LocalPushRule.isAllowedFromLocalCaller("configUpdated"));
        assertTrue(LocalPushRule.isAllowedFromLocalCaller("runApp"));
        assertTrue(LocalPushRule.isAllowedFromLocalCaller("myplugin.event"));
    }

    @Test
    public void aMissingTypeIsRefused() {
        assertFalse(LocalPushRule.isAllowedFromLocalCaller(null));
    }
}
