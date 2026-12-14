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

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks a push of type {@code impressbox.cmd} against docs/launcher-remote-commands.json, steps 1-8, in the order of
 * the contract. Step 9 (the executor) is not here. No Android classes: java.security and Jackson only.
 *
 * <p>Order matters (each test vector has one right answer): the device check comes before expiry, and the id is stored
 * at step 6 whatever happens in steps 7 and 8.
 */
public final class CommandVerifier {

    static final int MAX_ENVELOPE_CHARS = 6000;
    static final int MAX_PAYLOAD_BYTES = 4096;
    static final long MAX_LIFETIME_SECONDS = 3600;
    static final long CLOCK_SKEW_SECONDS = 120;

    private static final Pattern B64URL = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern UUID_LOWER = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Set<String> FIELDS = new HashSet<>(Arrays.asList(
            "v", "id", "device", "cmd", "args", "iat", "exp", "actor"));

    private static final JsonFactory STRICT = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final ObjectMapper MAPPER = new ObjectMapper(STRICT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final CommandKeyRing keys;
    private final ServerTimeSource time;
    private final SeenIdStore seenIds;

    public CommandVerifier(CommandKeyRing keys, ServerTimeSource time, SeenIdStore seenIds) {
        this.keys = keys;
        this.time = time;
        this.seenIds = seenIds;
    }

    /**
     * @param envelope     the push payload exactly as received
     * @param deviceNumber this device's HMDM number
     */
    public VerifyResult verify(String envelope, String deviceNumber) {
        // Step 1: envelope format, key id, base64url
        if (envelope == null || envelope.length() > MAX_ENVELOPE_CHARS) {
            return bad(1, "envelope missing or too long");
        }
        String[] parts = envelope.split("\\.", -1);
        if (parts.length != 4 || !"ibc1".equals(parts[0])) {
            return bad(1, "not an ibc1 envelope");
        }
        String kid = parts[1];
        if (!CommandKeyRing.KID.matcher(kid).matches()) {
            return bad(1, "malformed key id");
        }
        PublicKey key = keys.get(kid);
        if (key == null) {
            return bad(1, "unknown key id");
        }
        if (!B64URL.matcher(parts[2]).matches() || !B64URL.matcher(parts[3]).matches()) {
            return bad(1, "not base64url");
        }
        byte[] payloadBytes;
        byte[] sig;
        try {
            payloadBytes = Base64.getUrlDecoder().decode(parts[2]);
            sig = Base64.getUrlDecoder().decode(parts[3]);
        } catch (IllegalArgumentException e) {
            return bad(1, "not base64url");
        }

        // Step 2: signature over the received characters "ibc1.<kid>.<payloadB64>"
        String signingInput = parts[0] + "." + parts[1] + "." + parts[2];
        if (!signatureValid(key, signingInput.getBytes(StandardCharsets.US_ASCII), sig)) {
            return bad(2, "signature does not verify");
        }

        // Step 3: payload shape
        if (payloadBytes.length > MAX_PAYLOAD_BYTES) {
            return arg(3, "payload too large");
        }
        JsonNode p;
        try {
            p = MAPPER.readTree(payloadBytes);
        } catch (Exception e) {
            return arg(3, "payload is not one JSON object without duplicate keys");
        }
        if (p == null || !p.isObject()) {
            return arg(3, "payload is not a JSON object");
        }
        for (Iterator<String> it = p.fieldNames(); it.hasNext(); ) {
            if (!FIELDS.contains(it.next())) {
                return arg(3, "unknown payload field");
            }
        }
        for (String f : FIELDS) {
            if (!p.has(f)) {
                return arg(3, "missing payload field " + f);
            }
        }
        JsonNode v = p.get("v");
        if (!v.isIntegralNumber() || !v.canConvertToInt() || v.asInt() != 1) {
            return arg(3, "v is not 1");
        }
        String id = text(p, "id");
        if (id == null || !UUID_LOWER.matcher(id).matches()) {
            return arg(3, "id is not a lower case UUID");
        }
        String device = text(p, "device");
        String cmd = text(p, "cmd");
        String actor = text(p, "actor");
        if (device == null || device.isEmpty() || device.length() > 100) {
            return arg(3, "bad device");
        }
        if (cmd == null || cmd.isEmpty()) {
            return arg(3, "bad cmd");
        }
        if (actor == null || actor.isEmpty() || actor.length() > 100) {
            return arg(3, "bad actor");
        }
        if (!p.get("args").isObject()) {
            return arg(3, "args is not an object");
        }
        JsonNode iatNode = p.get("iat");
        JsonNode expNode = p.get("exp");
        if (!isLong(iatNode) || !isLong(expNode)) {
            return arg(3, "iat or exp is not an integer");
        }
        long iat = iatNode.asLong();
        long exp = expNode.asLong();
        if (exp <= iat || exp - iat > MAX_LIFETIME_SECONDS) {
            return arg(3, "lifetime out of range");
        }

        // Step 4: this device
        if (deviceNumber == null || !deviceNumber.equals(device)) {
            return VerifyResult.refuse(CommandCode.WRONG_DEVICE, 4, "signed for another device").about(id, cmd, actor);
        }

        // Step 5: expiry against server time
        long now = time.nowSeconds();
        if (now < iat - CLOCK_SKEW_SECONDS || now > exp + CLOCK_SKEW_SECONDS) {
            return VerifyResult.refuse(CommandCode.EXPIRED, 5, "outside iat..exp").about(id, cmd, actor);
        }

        // Step 6: duplicate id; stored now, whatever happens next
        if (!seenIds.addIfAbsent(id)) {
            return VerifyResult.refuse(CommandCode.DUPLICATE, 6, "id already seen").about(id, cmd, actor);
        }

        // Step 7: known command, open to pushes
        if (!CommandSpecs.isPushCommand(cmd)) {
            return VerifyResult.refuse(CommandCode.UNKNOWN_COMMAND, 7, "unknown command").about(id, cmd, actor);
        }

        // Step 8: arguments
        String why = CommandSpecs.check(cmd, p.get("args"));
        if (why != null) {
            return arg(8, why).about(id, cmd, actor);
        }
        return VerifyResult.ok(new VerifiedCommand(kid, id, device, cmd, p.get("args"), iat, exp, actor));
    }

    private static boolean signatureValid(PublicKey key, byte[] input, byte[] sig) {
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(key);
            s.update(input);
            return s.verify(sig);
        } catch (Exception e) {
            return false; // includes a signature that is not DER
        }
    }

    private static boolean isLong(JsonNode n) {
        return n.isIntegralNumber() && n.canConvertToLong();
    }

    private static String text(JsonNode p, String name) {
        JsonNode n = p.get(name);
        return n != null && n.isTextual() ? n.asText() : null;
    }

    private static VerifyResult bad(int step, String why) {
        return VerifyResult.refuse(CommandCode.BAD_SIGNATURE, step, why);
    }

    private static VerifyResult arg(int step, String why) {
        return VerifyResult.refuse(CommandCode.BAD_ARGUMENT, step, why);
    }
}
