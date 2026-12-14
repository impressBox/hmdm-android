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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** What the push event may say about a message. Pure Java. */
public final class PushRules {

    /** The push types this build acts on (PushNotificationProcessor and the command entry). */
    private static final Set<String> HANDLED = new HashSet<>(Arrays.asList(
            "configUpdated", "runApp", "broadcast", "uninstallApp", "deleteFile", "purgeDir", "deleteDir",
            "permissiveMode", "runCommand", "reboot", "exitKiosk", "clearDownloadHistory", "intent",
            "grantPermissions", "adminPanel", "clearAppData", "impressbox.cmd"));

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9-]{8,64}");
    private static final int MAX_ENVELOPE_CHARS = 6000;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PushRules() {
    }

    /** False for types that are only passed on to other apps as a broadcast (and for configUpdating). */
    public static boolean handled(String messageType, boolean runCommandAllowed) {
        if ("runCommand".equals(messageType) && !runCommandAllowed) {
            return false;
        }
        return messageType != null && HANDLED.contains(messageType);
    }

    /**
     * The command id of an impressbox.cmd envelope {@code ibc1.<kid>.<payloadB64>.<sigB64>} as far as the text
     * shows it, or null. Nothing is verified here: the id is only a label to find the command's later events, and
     * it is accepted only when it looks like an id (letters, digits, dashes). Nothing else of the envelope leaves.
     */
    public static String commandId(String envelope) {
        if (envelope == null || envelope.length() > MAX_ENVELOPE_CHARS) {
            return null;
        }
        String[] p = envelope.split("\\.", 4);
        if (p.length < 3 || !"ibc1".equals(p[0])) {
            return null;
        }
        try {
            byte[] raw = Base64.getUrlDecoder().decode(p[2]);
            JsonNode n = MAPPER.readTree(raw);
            JsonNode id = n == null ? null : n.get("id");
            if (id == null || !id.isTextual()) {
                return null;
            }
            String s = id.asText();
            return SAFE_ID.matcher(s).matches() ? s : null;
        } catch (Exception e) {
            return null;
        }
    }
}
