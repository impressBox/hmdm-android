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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The three stages of a command as log lines, the same for push and local API: {@code received}, {@code started},
 * {@code result}. Each line is the stable prefix {@value #PREFIX}, the stage and one JSON object:
 * {@code IBCMD result {"id":...,"cmd":...,"actor":...,"code":0,"codeName":"OK","message":...,"data":{...}}}.
 * They go out through RemoteLogger for now; when the events queue (docs/launcher-events.json) is in, only the sink
 * changes. Secret arguments never get here; data keys named like a secret are replaced by "***".
 */
public final class CommandEvents {

    public static final String PREFIX = "IBCMD";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern SAFE_KID = Pattern.compile("[a-z0-9-]{1,32}");
    private static final Pattern SECRET_KEY = Pattern.compile("(?i).*(passphrase|password|secret|psk|token).*");

    private CommandEvents() {
    }

    /** A signed, well formed command that the verifier accepted: the identity is trusted. */
    public static String received(CommandRequest r, String kid) {
        ObjectNode n = identity(r.id, r.cmd, r.actor);
        n.put("caller", r.caller.label);
        n.put("kid", safeKid(kid));
        return line("received", n);
    }

    /** A command refused in steps 3-8. {@code id}, {@code cmd} and {@code actor} are null when step 3 refused. */
    public static String receivedRefused(VerifyResult v, String kid) {
        ObjectNode n = identity(v.id, v.cmd, v.actor);
        n.put("caller", CallerType.PUSH.label);
        n.put("kid", safeKid(kid));
        n.put("step", v.step);
        putResult(n, new CommandResult(v.code, v.message, null));
        return line("received", n);
    }

    /** Steps 1-2 failed: nothing of the payload is trusted, so only key id, length and SHA-256 of the envelope. */
    public static String rejected(String envelope, String kidGuess, int step) {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("kid", safeKid(kidGuess));
        n.put("length", envelope == null ? 0 : envelope.length());
        n.put("sha256", envelope == null ? "" : sha256(envelope));
        n.put("step", step);
        n.put("code", CommandCode.BAD_SIGNATURE.number);
        n.put("codeName", CommandCode.BAD_SIGNATURE.name());
        return line("received", n);
    }

    public static String started(CommandRequest r) {
        ObjectNode n = identity(r.id, r.cmd, r.actor);
        n.put("caller", r.caller.label);
        if (r.args != null && r.args.size() > 0) {
            n.set("args", redact(r.args));
        }
        return line("started", n);
    }

    public static String result(CommandRequest r, CommandResult res) {
        return result(r.id, r.cmd, r.actor, r.caller, res);
    }

    public static String result(String id, String cmd, String actor, CallerType caller, CommandResult res) {
        ObjectNode n = identity(id, cmd, actor);
        if (caller != null) {
            n.put("caller", caller.label);
        }
        putResult(n, res);
        return line("result", n);
    }

    /** The kid of an envelope as far as the text shows it, for a rejection line; "?" when it is not a key id. */
    public static String kidOf(String envelope) {
        if (envelope == null) {
            return "?";
        }
        String[] p = envelope.split("\\.", 3);
        return p.length >= 2 ? safeKid(p[1]) : "?";
    }

    static String safeKid(String kid) {
        return kid != null && SAFE_KID.matcher(kid).matches() ? kid : "?";
    }

    static JsonNode redact(JsonNode data) {
        if (data == null) {
            return MAPPER.createObjectNode();
        }
        JsonNode copy = data.deepCopy();
        redactInPlace(copy);
        return copy;
    }

    private static void redactInPlace(JsonNode node) {
        if (node.isObject()) {
            ObjectNode o = (ObjectNode) node;
            for (Iterator<Map.Entry<String, JsonNode>> it = o.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                if (SECRET_KEY.matcher(e.getKey()).matches()) {
                    e.setValue(com.fasterxml.jackson.databind.node.TextNode.valueOf("***"));
                } else {
                    redactInPlace(e.getValue());
                }
            }
        } else if (node.isArray()) {
            for (JsonNode c : node) {
                redactInPlace(c);
            }
        }
    }

    private static ObjectNode identity(String id, String cmd, String actor) {
        ObjectNode n = MAPPER.createObjectNode();
        if (id != null) {
            n.put("id", id);
        }
        if (cmd != null) {
            n.put("cmd", cmd);
        }
        if (actor != null) {
            n.put("actor", actor);
        }
        return n;
    }

    private static void putResult(ObjectNode n, CommandResult res) {
        n.put("code", res.code.number);
        n.put("codeName", res.code.name());
        n.put("message", res.message);
        if (res.data.size() > 0) {
            n.set("data", redact(res.data));
        }
    }

    private static String line(String stage, ObjectNode n) {
        return PREFIX + " " + stage + " " + n.toString();
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
