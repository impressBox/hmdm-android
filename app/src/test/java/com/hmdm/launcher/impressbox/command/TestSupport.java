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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Shared helpers of the verifier tests. */
final class TestSupport {

    static final long NOW = 1797206460L;
    static final String DEVICE = "TEST-DEVICE-0001";

    private TestSupport() {
    }

    static File repositoryRoot() {
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        while (dir != null) {
            if (new File(dir, "docs/launcher-remote-commands.json").isFile()) {
                return dir;
            }
            dir = dir.getParentFile();
        }
        throw new IllegalStateException("repository root not found from " + System.getProperty("user.dir"));
    }

    static JsonNode contract() throws IOException {
        return new ObjectMapper().readTree(new File(repositoryRoot(), "docs/launcher-remote-commands.json"));
    }

    static JsonNode eventsContract() throws IOException {
        return new ObjectMapper().readTree(new File(repositoryRoot(), "docs/launcher-events.json"));
    }

    static PublicKey spki(String base64) throws Exception {
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
    }

    static KeyPair newKeyPair() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** Signs payloadJson (sent as is) under kid with the private key of pair. */
    static String sign(KeyPair pair, String kid, String payloadJson) throws Exception {
        String input = "ibc1." + kid + "." + b64(payloadJson.getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(pair.getPrivate());
        s.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + b64(s.sign());
    }

    static String payload(String id, String device, String cmd, String argsJson, long iat, long exp) {
        return "{\"actor\":\"test:unit\",\"args\":" + argsJson + ",\"cmd\":\"" + cmd + "\",\"device\":\"" + device
                + "\",\"exp\":" + exp + ",\"iat\":" + iat + ",\"id\":\"" + id + "\",\"v\":1}";
    }

    /** The payload with an {@code sn} field (the serial the command is bound to). */
    static String withSn(String payloadJson, String sn) {
        return payloadJson.replace(",\"v\":1}", ",\"sn\":\"" + sn + "\",\"v\":1}");
    }
}
