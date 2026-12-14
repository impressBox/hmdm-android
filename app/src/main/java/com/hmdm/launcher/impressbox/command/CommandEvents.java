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
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The stages of a command as events, the same for push and local API: {@code received}, {@code started},
 * {@code result}, and {@code rejected} for an envelope that failed key or signature. Each is a {@link CommandEvent}:
 * the contract document (launcher.cmd.received/started/result/rejected of docs/launcher-events.json) and one
 * devicelog line, the stable prefix {@value #PREFIX}, the stage and one JSON object:
 * {@code IBCMD result {"id":...,"cmd":...,"actor":...,"code":0,"codeName":"OK","message":...,"data":{...}}}.
 * Arguments marked secret in the remote commands contract never get here (see {@link CommandSecrets}); keys named
 * like a secret in args and data are replaced by "***" in the line, and the document builder masks them again.
 */
public final class CommandEvents {

    public static final String PREFIX = "IBCMD";
    public static final String TYPE_RECEIVED = "launcher.cmd.received";
    public static final String TYPE_STARTED = "launcher.cmd.started";
    public static final String TYPE_RESULT = "launcher.cmd.result";
    public static final String TYPE_REJECTED = "launcher.cmd.rejected";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern SAFE_KID = Pattern.compile("[a-z0-9-]{1,32}");
    private static final Pattern SECRET_KEY = Pattern.compile("(?i).*(passphrase|password|secret|psk|token).*");
    private static final int MAX_REASON = 500;

    private CommandEvents() {
    }

    /** True for the lines that carry a document of their own (received, result): the ELK hook skips them. */
    public static boolean isDocumentedLine(String line) {
        return line != null && (line.startsWith(PREFIX + " " + CommandEvent.RESULT + " ")
                || line.startsWith(PREFIX + " " + CommandEvent.RECEIVED + " "));
    }

    /** A signed, well formed command that the verifier accepted (push) or an allowed caller sent (local API). */
    public static CommandEvent received(CommandRequest r, VerifiedCommand signed) {
        ObjectNode n = identity(r.id, r.cmd, r.actor);
        n.put("caller", r.caller.label);
        if (signed != null) {
            n.put("kid", safeKid(signed.kid));
        }
        Map<String, Object> p = payloadIdentity(r.id, r.cmd, r.actor, r.caller.label);
        p.put("args", plain(CommandSecrets.maskArgs(r.cmd, r.args)));
        if (signed != null) {
            p.put("iat", signed.iat);
            p.put("exp", signed.exp);
        }
        if (r.caller == CallerType.LOCAL_API) {
            p.put("caller", localCaller(r.actor));
        }
        return new CommandEvent(CommandEvent.RECEIVED, EventSink.INFO, TYPE_RECEIVED, "info",
                "Command " + r.cmd + " from " + r.actor + " received (" + r.caller.label + ")", p,
                line(CommandEvent.RECEIVED, n), false);
    }

    /** A command refused in steps 3-8. {@code id}, {@code cmd} and {@code actor} are null when step 3 refused. */
    public static CommandEvent receivedRefused(VerifyResult v, String kid) {
        ObjectNode n = identity(v.id, v.cmd, v.actor);
        n.put("caller", CallerType.PUSH.label);
        n.put("kid", safeKid(kid));
        n.put("step", v.step);
        putResult(n, new CommandResult(v.code, v.message, null));
        Map<String, Object> p = payloadIdentity(v.id, v.cmd, v.actor, CallerType.PUSH.label);
        p.put("code", v.code.number);
        p.put("codeName", v.code.name());
        p.put("reason", clip(v.message));
        String what = v.cmd == null ? "Command" : "Command " + v.cmd;
        String from = v.actor == null ? "" : " from " + v.actor;
        return new CommandEvent(CommandEvent.RECEIVED, EventSink.WARN, TYPE_RECEIVED, "warn",
                what + from + " refused: " + v.code.name() + " (" + clip(v.message) + ")", p,
                line(CommandEvent.RECEIVED, n), true);
    }

    /**
     * Steps 1-2 failed: nothing of the payload is trusted, so only key id, length and SHA-256 of the envelope.
     * @param suppressed rejected envelopes that were not reported since the last report (the hourly limit)
     */
    public static CommandEvent rejected(String envelope, String kidGuess, int step, int suppressed) {
        String kid = safeKid(kidGuess);
        int length = envelope == null ? 0 : envelope.length();
        String sha = envelope == null ? "" : sha256(envelope);
        ObjectNode n = MAPPER.createObjectNode();
        n.put("kid", kid);
        n.put("length", length);
        n.put("sha256", sha);
        n.put("step", step);
        n.put("code", CommandCode.BAD_SIGNATURE.number);
        n.put("codeName", CommandCode.BAD_SIGNATURE.name());
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("code", CommandCode.BAD_SIGNATURE.number);
        p.put("codeName", CommandCode.BAD_SIGNATURE.name());
        if (!"?".equals(kid)) {
            p.put("keyId", kid);
        }
        p.put("envelopeBytes", length);
        p.put("envelopeSha256", sha);
        if (suppressed > 0) {
            p.put("suppressed", suppressed);
        }
        return new CommandEvent(CommandEvent.REJECTED, EventSink.WARN, TYPE_REJECTED, "warn",
                "Command envelope rejected: BAD_SIGNATURE (" + ("?".equals(kid) ? "no key id" : "key " + kid) + ", "
                        + length + " bytes)", p, line(CommandEvent.RECEIVED, n), true);
    }

    /** The executor took the command. The line also lists the arguments (secrets hidden), the document does not. */
    public static CommandEvent started(CommandRequest r) {
        ObjectNode n = identity(r.id, r.cmd, r.actor);
        n.put("caller", r.caller.label);
        if (r.args != null && r.args.size() > 0) {
            n.set("args", redact(CommandSecrets.maskArgs(r.cmd, r.args)));
        }
        return new CommandEvent(CommandEvent.STARTED, EventSink.INFO, TYPE_STARTED, "info",
                "Command " + r.cmd + " started", payloadIdentity(r.id, r.cmd, r.actor, r.caller.label),
                line(CommandEvent.STARTED, n), false);
    }

    /** The result of a command that ran in this process; durationMs from received to now. */
    public static CommandEvent result(CommandRequest r, CommandResult res, long durationMs) {
        return result(r.id, r.cmd, r.actor, r.caller.label, res, durationMs, false);
    }

    /** A result that came due later (reboot, restart): proven by its effect when it is OK. */
    public static CommandEvent pendingResult(PendingStore.Record rec, CommandResult res, long durationMs) {
        return result(rec.id, rec.cmd, rec.actor, rec.via, res, durationMs, res.code == CommandCode.OK);
    }

    private static CommandEvent result(String id, String cmd, String actor, String via, CommandResult res,
                                       long durationMs, boolean confirmedByEffect) {
        ObjectNode n = identity(id, cmd, actor);
        if (via != null) {
            n.put("caller", via);
        }
        putResult(n, res);
        Map<String, Object> p = payloadIdentity(id, cmd, actor, via);
        p.put("code", res.code.number);
        p.put("codeName", res.code.name());
        p.put("message", res.message);
        if (res.data.size() > 0) {
            p.put("data", plain(res.data));
        }
        p.put("durationMs", Math.max(0, durationMs));
        if (confirmedByEffect) {
            p.put("confirmedByEffect", true);
        }
        boolean ok = res.code == CommandCode.OK;
        boolean failed = res.code == CommandCode.FAILED || res.code == CommandCode.ROLLED_BACK;
        return new CommandEvent(CommandEvent.RESULT, ok ? EventSink.INFO : EventSink.WARN, TYPE_RESULT,
                ok ? "info" : failed ? "error" : "warn",
                "Command " + cmd + ": " + res.code.name() + ", " + res.message, p, line(CommandEvent.RESULT, n), true);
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
                    e.setValue(com.fasterxml.jackson.databind.node.TextNode.valueOf(CommandSecrets.MASK));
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

    /** Jackson tree to plain Map / List / String / Long / Double / Boolean, in the order of the tree. */
    static Object plain(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) {
            return null;
        }
        if (n.isObject()) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                m.put(e.getKey(), plain(e.getValue()));
            }
            return m;
        }
        if (n.isArray()) {
            List<Object> l = new ArrayList<>();
            for (JsonNode c : n) {
                l.add(plain(c));
            }
            return l;
        }
        if (n.isBoolean()) {
            return n.booleanValue();
        }
        if (n.isIntegralNumber()) {
            return n.longValue();
        }
        if (n.isNumber()) {
            double d = n.doubleValue();
            return Double.isNaN(d) || Double.isInfinite(d) ? null : d;
        }
        return n.asText();
    }

    private static Map<String, Object> payloadIdentity(String id, String cmd, String actor, String via) {
        Map<String, Object> p = new LinkedHashMap<>();
        if (id != null) {
            p.put("cmdId", id);
        }
        if (cmd != null) {
            p.put("cmd", cmd);
        }
        if (actor != null) {
            p.put("actor", actor);
        }
        if (via != null) {
            p.put("via", via);
        }
        return p;
    }

    // The local API actor is "localApi:<package>"
    private static String localCaller(String actor) {
        return actor != null && actor.startsWith("localApi:") ? actor.substring("localApi:".length()) : actor;
    }

    private static String clip(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= MAX_REASON ? s : s.substring(0, MAX_REASON);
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
