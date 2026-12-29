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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

public class PushRulesTest {

    private static String envelope(String payloadJson) {
        String b = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        return "ibc1.prod-2026-12." + b + ".c2lnbmF0dXJl";
    }

    @Test
    public void commandIdIsReadFromTheEnvelopeAndNothingElse() {
        String id = "7b1d6f0e-3c1a-4e55-9a51-0c9d2f6f4a10";
        String env = envelope("{\"v\":1,\"id\":\"" + id + "\",\"device\":\"LAB_X\",\"cmd\":\"reboot\",\"args\":{\"pin\":\"1234\"}}");
        assertEquals(id, PushRules.commandId(env));
    }

    @Test
    public void commandIdIsNullForAnythingThatDoesNotLookRight() {
        assertNull(PushRules.commandId(null));
        assertNull(PushRules.commandId(""));
        assertNull(PushRules.commandId("not an envelope"));
        assertNull(PushRules.commandId("ibc2.k." + "e30" + ".sig"));
        assertNull(PushRules.commandId("ibc1.k.%%%%.sig"));
        assertNull(PushRules.commandId(envelope("{\"v\":1}")));
        assertNull(PushRules.commandId(envelope("{\"id\":42}")));
        assertNull("spaces and quotes are not an id", PushRules.commandId(envelope("{\"id\":\"a b\\\" c\"}")));
        assertNull("too short", PushRules.commandId(envelope("{\"id\":\"abc\"}")));
        StringBuilder big = new StringBuilder("ibc1.k.");
        for (int i = 0; i < 6100; i++) {
            big.append('A');
        }
        assertNull("longer than the contract allows", PushRules.commandId(big.toString()));
    }

    @Test
    public void handledMatchesWhatTheProcessorActsOn() {
        for (String t : new String[]{"configUpdated", "runApp", "broadcast", "uninstallApp", "deleteFile", "purgeDir",
                "deleteDir", "permissiveMode", "reboot", "exitKiosk", "clearDownloadHistory", "intent",
                "grantPermissions", "adminPanel", "clearAppData", "impressbox.cmd", "runCommand"}) {
            assertTrue(t, PushRules.handled(t, true));
        }
        assertFalse("passed on to other apps only", PushRules.handled("configUpdating", true));
        assertFalse(PushRules.handled("somePluginMessage", true));
        assertFalse(PushRules.handled(null, true));
        assertFalse("refused by the build flag", PushRules.handled("runCommand", false));
        assertTrue(PushRules.handled("reboot", false));
    }
}
