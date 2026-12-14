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
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.Test;

public class CommandEventsTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode body(String line, String stage) throws Exception {
        assertTrue(line, line.startsWith("IBCMD " + stage + " {"));
        return mapper.readTree(line.substring(("IBCMD " + stage + " ").length()));
    }

    @Test
    public void rejectedLineHasKeyIdLengthAndHashOnly() throws Exception {
        String envelope = "ibc1.prod-2026.QUJD.RkdI";
        JsonNode n = body(CommandEvents.rejected(envelope, CommandEvents.kidOf(envelope), 2), "received");
        assertEquals("prod-2026", n.get("kid").asText());
        assertEquals(envelope.length(), n.get("length").asInt());
        assertEquals(64, n.get("sha256").asText().length());
        assertEquals(11, n.get("code").asInt());
        assertFalse(n.has("id"));
        assertFalse(n.has("cmd"));
        assertFalse(n.has("actor"));
        assertFalse(n.toString().contains("QUJD"));
    }

    @Test
    public void aHostileKeyIdIsNotCopiedIntoTheLog() {
        assertEquals("?", CommandEvents.kidOf("ibc1.A B\nC.x.y"));
        assertEquals("?", CommandEvents.kidOf("garbage"));
        assertEquals("?", CommandEvents.kidOf(null));
        assertEquals("?", CommandEvents.kidOf("ibc1." + new String(new char[40]).replace('\0', 'a') + ".x.y"));
    }

    @Test
    public void resultLineHoldsCodeNameMessageAndData() throws Exception {
        ObjectNode d = mapper.createObjectNode();
        d.put("bootCount", 7);
        JsonNode n = body(CommandEvents.result("id-1", "reboot", "user:1", CallerType.PUSH,
                new CommandResult(CommandCode.RATE_LIMITED, "slow down", d)), "result");
        assertEquals(13, n.get("code").asInt());
        assertEquals("RATE_LIMITED", n.get("codeName").asText());
        assertEquals("slow down", n.get("message").asText());
        assertEquals(7, n.get("data").get("bootCount").asInt());
        assertEquals("push", n.get("caller").asText());
    }

    @Test
    public void secretLookingKeysAreHiddenEverywhere() throws Exception {
        ObjectNode d = mapper.createObjectNode();
        d.putObject("net").put("Passphrase", "x").put("ssid", "ok");
        d.putArray("list").addObject().put("apiToken", "t");
        String line = CommandEvents.result("i", "wifiAdd", "a", null, new CommandResult(CommandCode.OK, "m", d));
        assertFalse(line.contains("\"x\""));
        assertFalse(line.contains("\"t\""));
        assertTrue(line.contains("\"ssid\":\"ok\""));
    }

    @Test
    public void messagesWithNewlinesStayOneLine() {
        String line = CommandEvents.result("i", "reboot", "a", null,
                new CommandResult(CommandCode.FAILED, "a\nb\r\nc", null));
        assertFalse(line.contains("\n"));
        assertFalse(line.contains("\r"));
    }
}
