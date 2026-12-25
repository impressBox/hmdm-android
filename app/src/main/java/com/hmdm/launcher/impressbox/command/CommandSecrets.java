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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The arguments that docs/launcher-remote-commands.json marks "secret" (a test compares this table with the file).
 * They are carried as *** in every event, whatever their value.
 */
public final class CommandSecrets {

    public static final String MASK = "***";

    private static final Map<String, Set<String>> SECRET_ARGS = new HashMap<>();

    static {
        SECRET_ARGS.put("wifiAdd", Collections.singleton("passphrase"));
    }

    private CommandSecrets() {
    }

    /** Names of the secret arguments of a command (empty when none). */
    public static Set<String> secretArgs(String cmd) {
        Set<String> s = cmd == null ? null : SECRET_ARGS.get(cmd);
        return s == null ? Collections.<String>emptySet() : s;
    }

    static Set<String> commandsWithSecrets() {
        return SECRET_ARGS.keySet();
    }

    /** A copy of the arguments with every secret argument replaced by ***; the input is not changed. */
    public static JsonNode maskArgs(String cmd, JsonNode args) {
        if (args == null || !args.isObject()) {
            return args;
        }
        ObjectNode copy = ((ObjectNode) args).deepCopy();
        for (String name : secretArgs(cmd)) {
            if (copy.has(name)) {
                copy.set(name, TextNode.valueOf(MASK));
            }
        }
        return copy;
    }
}
