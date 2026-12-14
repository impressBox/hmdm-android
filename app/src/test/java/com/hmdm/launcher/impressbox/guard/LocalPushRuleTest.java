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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LocalPushRuleTest {

    @Test
    public void onlyThePluginTypesAreAllowed() {
        for (String t : new String[]{"configUpdated", "runApp", "broadcast", "textMessage", " runApp "}) {
            assertTrue(t, LocalPushRule.isAllowedFromLocalCaller(t));
        }
        assertEquals(4, LocalPushRule.allowedTypes().size());
    }

    @Test
    public void everyOtherTypeIsRefused() {
        for (String t : new String[]{"runCommand", "deleteFile", "deleteDir", "purgeDir", "reboot", "impressbox.cmd",
                "uninstallApp", "grantPermissions", "clearAppData", "exitKiosk", "adminPanel", "permissiveMode",
                "intent", "clearDownloadHistory", "myplugin.event", "RUNAPP", "", "configUpdating"}) {
            assertFalse(t, LocalPushRule.isAllowedFromLocalCaller(t));
        }
    }

    @Test
    public void aMissingTypeIsRefused() {
        assertFalse(LocalPushRule.isAllowedFromLocalCaller(null));
    }

    @Test
    public void refusalLogIsRateLimitedPerType() {
        LocalPushRule.RefusalLog log = new LocalPushRule.RefusalLog();
        assertTrue(log.shouldLog("intent", 1000));
        assertFalse(log.shouldLog("intent", 1000 + 59_000));
        assertTrue(log.shouldLog("reboot", 2000));
        assertTrue(log.shouldLog("intent", 1000 + LocalPushRule.LOG_INTERVAL_MS));
        assertTrue("clock stepped back", log.shouldLog("intent", 10));
        assertTrue(log.shouldLog(null, 5));
    }

    @Test
    public void refusalLogStaysBounded() {
        LocalPushRule.RefusalLog log = new LocalPushRule.RefusalLog();
        for (int i = 0; i < 1000; i++) {
            assertTrue(log.shouldLog("t" + i, 1));
        }
    }
}
