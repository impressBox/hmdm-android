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
import java.util.function.Consumer;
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
    /** {@code sn}: the hardware serial of the device the command is for (optional in the format, see step 4). */
    private static final String SERIAL_FIELD = "sn";

    private static final JsonFactory STRICT = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final ObjectMapper MAPPER = new ObjectMapper(STRICT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final CommandKeyRing keys;
    private final ServerTimeSource time;
    private final SeenIdStore seenIds;
    private final DeviceSerial serial;
    private final boolean requireSerial;
    private final Consumer<String> log;
    private boolean loggedNoSerial;
    private boolean loggedLabNoSn;

    /** A verifier that cannot read the device serial: the HMDM number is the only identity checked. */
    public CommandVerifier(CommandKeyRing keys, ServerTimeSource time, SeenIdStore seenIds) {
        this(keys, time, seenIds, () -> null, false, s -> { });
    }

    /**
     * @param serial        this device's hardware serial (null from it = unknown)
     * @param requireSerial true for release builds: an envelope without {@code sn} is refused on a device that knows
     *                      its serial, so a server cannot strip the binding. Lab builds accept it and log it.
     * @param log           one line per notable decision (never an envelope)
     */
    public CommandVerifier(CommandKeyRing keys, ServerTimeSource time, SeenIdStore seenIds, DeviceSerial serial,
                           boolean requireSerial, Consumer<String> log) {
        this.keys = keys;
        this.time = time;
        this.seenIds = seenIds;
        this.serial = serial;
        this.requireSerial = requireSerial;
        this.log = log;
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
            String name = it.next();
            if (!FIELDS.contains(name) && !SERIAL_FIELD.equals(name)) {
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
        String sn = null;
        if (p.has(SERIAL_FIELD)) {
            sn = text(p, SERIAL_FIELD);
            if (sn == null || !DeviceSerial.ENVELOPE_SN.matcher(sn).matches()) {
                return arg(3, "bad sn");
            }
        }
        JsonNode iatNode = p.get("iat");
        JsonNode expNode = p.get("exp");
        if (!isLong(iatNode) || !isLong(expNode)) {
            return arg(3, "iat or exp is not an integer");
        }
        long iat = iatNode.asLong();
        long exp = expNode.asLong();
        // range first: no subtraction on values that can overflow
        if (iat < ServerClock.MIN_SECONDS || iat >= ServerClock.MAX_SECONDS
                || exp < ServerClock.MIN_SECONDS || exp >= ServerClock.MAX_SECONDS) {
            return arg(3, "iat or exp out of range");
        }
        if (exp <= iat || exp - iat > MAX_LIFETIME_SECONDS) {
            return arg(3, "lifetime out of range");
        }

        // Step 4: this device: the HMDM number, and the hardware serial where the device can read it
        if (deviceNumber == null || !deviceNumber.equals(device)) {
            return VerifyResult.refuse(CommandCode.WRONG_DEVICE, 4, "signed for another device").about(id, cmd, actor);
        }
        String serialRefusal = serialRefusal(sn);
        if (serialRefusal != null) {
            return VerifyResult.refuse(CommandCode.WRONG_DEVICE, 4, serialRefusal).about(id, cmd, actor);
        }

        // Step 5: expiry against server time
        long now = time.nowSeconds();
        if (now < iat - CLOCK_SKEW_SECONDS || now > exp + CLOCK_SKEW_SECONDS) {
            return VerifyResult.refuse(CommandCode.EXPIRED, 5, "outside iat..exp").about(id, cmd, actor);
        }
        // an envelope signed long before the newest accepted one is expired whatever the clock says
        if (iat < seenIds.iatMark() - MAX_LIFETIME_SECONDS - 2 * CLOCK_SKEW_SECONDS) {
            return VerifyResult.refuse(CommandCode.EXPIRED, 5, "older than the newest accepted command")
                    .about(id, cmd, actor);
        }

        // Step 6: duplicate id; stored now, whatever happens next
        switch (seenIds.add(id, iat, exp, now)) {
            case ADDED:
                break;
            case FULL:
                // every slot holds an id that is still valid: refuse rather than forget one
                return VerifyResult.refuse(CommandCode.RATE_LIMITED, 6, "too many live command ids")
                        .about(id, cmd, actor);
            case UNSAVED:
                // not a replay: the state files cannot be written (full or broken storage). The code must say so,
                // or an operator reads DUPLICATE and never looks at the disk.
                return VerifyResult.refuse(CommandCode.FAILED, 6, "state not writable").about(id, cmd, actor);
            default:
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

    /** Null when the serial binding holds, else the reason. */
    private String serialRefusal(String sn) {
        String own;
        try {
            own = DeviceSerial.clean(serial.serial());
        } catch (RuntimeException e) {
            own = null;
        }
        if (own == null) {
            if (!loggedNoSerial) {
                loggedNoSerial = true;
                log.accept("IBCMD device serial unknown: commands are checked by device number only");
            }
            return null;
        }
        if (sn == null) {
            if (requireSerial) {
                log.accept("IBCMD command without serial refused");
                return "envelope carries no serial";
            }
            if (!loggedLabNoSn) {
                loggedLabNoSn = true;
                log.accept("IBCMD lab build: command without serial accepted");
            }
            return null;
        }
        if (!DeviceSerial.same(own, sn)) {
            log.accept("IBCMD command signed for another serial refused");
            return "signed for another serial";
        }
        return null;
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
