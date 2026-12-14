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

import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The compiled list of key id to public key. There is no way to add a key at run time.
 * Production gets it only from {@link #fromConfig(String, BuildKind)}, which drops every key whose id the build kind
 * does not allow; the {@code test-} prefix is allowed by no configurable kind.
 */
public final class CommandKeyRing {

    static final Pattern KID = Pattern.compile("[a-z0-9-]{1,32}");

    private final Map<String, PublicKey> keys;

    private CommandKeyRing(Map<String, PublicKey> keys) {
        this.keys = Collections.unmodifiableMap(keys);
    }

    /**
     * @param config comma separated {@code kid=base64(X.509 SPKI)} pairs (BuildConfig.COMMAND_PUBLIC_KEYS)
     * @param kind   the kind of this build; null gives an empty ring
     * @throws IllegalArgumentException for a malformed entry or a key that is not P-256 (a build error)
     */
    public static CommandKeyRing fromConfig(String config, BuildKind kind) {
        if (kind == BuildKind.UNIT_TEST) {
            throw new IllegalArgumentException("UNIT_TEST is not a build kind");
        }
        return parse(config, kind);
    }

    /** For JVM tests only: all prefixes accepted. */
    public static CommandKeyRing forUnitTests(Map<String, PublicKey> keys) {
        Map<String, PublicKey> copy = new HashMap<>(keys);
        for (String kid : copy.keySet()) {
            if (!KID.matcher(kid).matches()) {
                throw new IllegalArgumentException("bad key id " + kid);
            }
        }
        return new CommandKeyRing(copy);
    }

    static CommandKeyRing parse(String config, BuildKind kind) {
        Map<String, PublicKey> map = new HashMap<>();
        if (kind == null || config == null || config.trim().isEmpty()) {
            return new CommandKeyRing(map);
        }
        for (String entry : config.split(",")) {
            entry = entry.trim();
            if (entry.isEmpty()) {
                continue;
            }
            int eq = entry.indexOf('=');
            if (eq < 1) {
                throw new IllegalArgumentException("bad key entry, expected kid=base64");
            }
            String kid = entry.substring(0, eq).trim();
            if (!KID.matcher(kid).matches()) {
                throw new IllegalArgumentException("bad key id " + kid);
            }
            if (!kind.allowsKid(kid)) {
                continue; // not for this kind of build: never loaded
            }
            map.put(kid, decode(entry.substring(eq + 1).trim()));
        }
        return new CommandKeyRing(map);
    }

    private static PublicKey decode(String spkiBase64) {
        try {
            PublicKey key = KeyFactory.getInstance("EC")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(spkiBase64)));
            if (!(key instanceof ECPublicKey) || ((ECPublicKey) key).getParams().getOrder().bitLength() != 256) {
                throw new IllegalArgumentException("not a P-256 key");
            }
            return key;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("bad public key: " + e.getMessage());
        }
    }

    /** The key of this id, null when the id is not on the list. */
    PublicKey get(String kid) {
        return keys.get(kid);
    }

    public int size() {
        return keys.size();
    }

    public boolean contains(String kid) {
        return keys.containsKey(kid);
    }
}
