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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.Test;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/** The secret arguments of the table are those that docs/launcher-remote-commands.json marks "secret". */
public class CommandSecretsTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void tableMatchesTheContract() throws Exception {
        Set<String> fromContract = new HashSet<>();
        JsonNode commands = TestSupport.contract().get("commands");
        for (Iterator<Map.Entry<String, JsonNode>> it = commands.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> c = it.next();
            JsonNode args = c.getValue().get("args");
            if (args == null) {
                continue;
            }
            for (Iterator<Map.Entry<String, JsonNode>> a = args.fields(); a.hasNext(); ) {
                Map.Entry<String, JsonNode> arg = a.next();
                if (arg.getValue().isTextual() && arg.getValue().asText().matches("(?i).*\\bsecret\\b.*")) {
                    fromContract.add(c.getKey() + "." + arg.getKey());
                }
            }
        }
        Set<String> fromTable = new HashSet<>();
        for (String cmd : CommandSecrets.commandsWithSecrets()) {
            for (String arg : CommandSecrets.secretArgs(cmd)) {
                fromTable.add(cmd + "." + arg);
            }
        }
        assertTrue("the contract marks at least one secret argument", !fromContract.isEmpty());
        assertEquals(fromContract, fromTable);
    }

    @Test
    public void aSecretArgumentBecomesStarsWhateverItsValue() {
        ObjectNode args = mapper.createObjectNode().put("ssid", "lab").put("passphrase", "hunter2");
        JsonNode masked = CommandSecrets.maskArgs("wifiAdd", args);
        assertEquals("***", masked.get("passphrase").asText());
        assertEquals("lab", masked.get("ssid").asText());
        assertEquals("hunter2", args.get("passphrase").asText());
        ObjectNode odd = mapper.createObjectNode();
        odd.putObject("passphrase").put("a", 1);
        assertEquals("***", CommandSecrets.maskArgs("wifiAdd", odd).get("passphrase").asText());
    }

    @Test
    public void otherCommandsAndMissingArgsAreLeftAlone() {
        ObjectNode args = mapper.createObjectNode().put("passphrase", "x");
        assertEquals("x", CommandSecrets.maskArgs("reboot", args).get("passphrase").asText());
        ObjectNode none = mapper.createObjectNode().put("ssid", "a");
        assertTrue(!CommandSecrets.maskArgs("wifiAdd", none).has("passphrase"));
        assertSame(null, CommandSecrets.maskArgs("wifiAdd", null));
    }
}
