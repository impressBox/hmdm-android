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

package com.hmdm.launcher.impressbox.command;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;

import org.junit.Test;

import java.util.Iterator;
import java.util.Map;

/** The policy table must say what docs/launcher-remote-commands.json says: level, minSdk, callers, limit. */
public class CommandPolicyTest {

    @Test
    public void tableMatchesTheContract() throws Exception {
        JsonNode commands = TestSupport.contract().get("commands");
        assertEquals(commands.size(), CommandPolicy.all().size());
        for (Iterator<Map.Entry<String, JsonNode>> it = commands.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            CommandPolicy.Entry p = CommandPolicy.get(e.getKey());
            assertNotNull("missing in policy: " + e.getKey(), p);
            JsonNode c = e.getValue();
            assertEquals(e.getKey(), c.get("level").asText().toUpperCase(java.util.Locale.ROOT), p.level.name());
            assertEquals(e.getKey(), c.get("minSdk").asInt(), p.minSdk);
            boolean push = false;
            boolean local = false;
            for (JsonNode caller : c.get("callers")) {
                push |= "push".equals(caller.asText());
                local |= "localApi".equals(caller.asText());
            }
            assertEquals(e.getKey(), push, p.push);
            assertEquals(e.getKey(), local, p.localApi);
            assertEquals(e.getKey(), c.get("limit").get("max").asInt(), p.max);
            assertEquals(e.getKey(), c.get("limit").get("perSeconds").asLong(), p.perSeconds);
            assertEquals(e.getKey(), c.get("limit").path("minIntervalSeconds").asLong(0), p.minIntervalSeconds);
        }
    }

    @Test
    public void pushCommandsOfTheVerifierAreThoseOfThePolicy() {
        for (CommandPolicy.Entry e : CommandPolicy.all().values()) {
            assertEquals(e.name, e.push, CommandSpecs.isPushCommand(e.name));
        }
    }

    @Test
    public void unknownNameHasNoEntry() {
        assertEquals(null, CommandPolicy.get("rm"));
        assertEquals(null, CommandPolicy.get(null));
    }

    @Test
    public void onlyAnAdbSessionCloseIsExemptFromItsLimit() {
        com.fasterxml.jackson.databind.ObjectMapper m = new com.fasterxml.jackson.databind.ObjectMapper();
        assertTrue(CommandPolicy.limitExempt("adbSession", m.createObjectNode().put("minutes", 0)));
        assertFalse(CommandPolicy.limitExempt("adbSession", m.createObjectNode().put("minutes", 1)));
        assertFalse(CommandPolicy.limitExempt("adbSession", m.createObjectNode().put("minutes", "0")));
        assertFalse(CommandPolicy.limitExempt("adbSession", m.createObjectNode()));
        assertFalse(CommandPolicy.limitExempt("adbSession", null));
        assertFalse(CommandPolicy.limitExempt("reboot", m.createObjectNode().put("minutes", 0)));
        assertFalse(CommandPolicy.limitExempt(null, m.createObjectNode().put("minutes", 0)));
    }
}
