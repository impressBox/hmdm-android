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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** The result of a command: code, message (at most 500 characters) and data (at most 16384 bytes as JSON). */
public final class CommandResult {

    public static final int MAX_MESSAGE = 500;
    public static final int MAX_DATA_BYTES = 16384;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public final CommandCode code;
    public final String message;
    /** Never null. */
    public final ObjectNode data;

    public CommandResult(CommandCode code, String message, ObjectNode data) {
        this.code = code;
        this.message = clip(message);
        this.data = limit(data);
    }

    public static CommandResult of(CommandCode code, String message) {
        return new CommandResult(code, message, null);
    }

    public static CommandResult ok(String message) {
        return new CommandResult(CommandCode.OK, message, null);
    }

    public static ObjectNode newData() {
        return MAPPER.createObjectNode();
    }

    /** A refusal does not use the limit of its command (the executor gives it back). */
    public boolean isRefusal() {
        switch (code) {
            case BAD_ARGUMENT:
            case NOT_DEVICE_OWNER:
            case UNSUPPORTED:
            case MANAGED_BY_CONFIG:
            case REFUSED:
            case NEEDS_PRIVILEGE:
            case UNKNOWN_COMMAND:
                return true;
            default:
                return false;
        }
    }

    private static String clip(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= MAX_MESSAGE ? s : s.substring(0, MAX_MESSAGE);
    }

    private static ObjectNode limit(ObjectNode data) {
        if (data == null) {
            return MAPPER.createObjectNode();
        }
        if (data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_DATA_BYTES) {
            ObjectNode cut = MAPPER.createObjectNode();
            cut.put("truncated", true);
            return cut;
        }
        return data;
    }
}
