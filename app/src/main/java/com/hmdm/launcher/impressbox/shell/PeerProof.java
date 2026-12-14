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
package com.hmdm.launcher.impressbox.shell;

import java.security.SecureRandom;
import java.util.function.Supplier;

/**
 * Proof that the peer on the local ADB port is the system's adbd and not an app that listens there. Only a shell
 * (or root) can write a global setting, and the launcher can read it through the settings provider, so: write a fresh
 * random value through the connection, read it back through the platform, delete it. A peer that merely speaks the ADB
 * protocol cannot make the value appear. No proof, no trust. Pure state machine; the shell and the reader are given.
 */
public final class PeerProof {

    /** The settings key the nonce uses. */
    public static final String KEY = "impressbox_peer_proof";

    /** Runs one shell command through the connection under test; returns the exit code, null when it timed out. */
    public interface Runner {
        Integer exit(String command) throws Exception;
    }

    /** Reads a global setting through the platform (Settings.Global), not through the connection. */
    public interface Reader {
        String read(String key) throws Exception;
    }

    public static final class Outcome {
        public final boolean trusted;
        public final String detail;
        public final boolean cleanedUp;

        Outcome(boolean trusted, String detail, boolean cleanedUp) {
            this.trusted = trusted;
            this.detail = detail;
            this.cleanedUp = cleanedUp;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private PeerProof() {
    }

    /** 32 lowercase hex characters from a secure random source. */
    public static String randomNonce() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        }
        return sb.toString();
    }

    public static Outcome verify(Runner shell, Reader reader, Supplier<String> nonceSource) {
        String nonce = nonceSource.get();
        if (nonce == null || !nonce.matches("[0-9a-f]{16,64}")) {
            return new Outcome(false, "no usable nonce", true);
        }
        boolean wrote = false;
        boolean trusted = false;
        String detail;
        try {
            Integer put = shell.exit("settings put global " + KEY + " " + nonce);
            wrote = true;
            if (put == null || put != 0) {
                detail = "the settings write did not succeed";
            } else {
                String seen = reader.read(KEY);
                trusted = nonce.equals(seen);
                detail = trusted ? "proved" : "the written value was not seen";
            }
        } catch (Exception e) {
            detail = "proof failed: " + e.getClass().getSimpleName();
        }
        boolean cleaned = true;
        if (wrote) {
            try {
                Integer del = shell.exit("settings delete global " + KEY);
                cleaned = del != null && del == 0;
            } catch (Exception e) {
                cleaned = false;
            }
        }
        return new Outcome(trusted, cleaned ? detail : detail + " (cleanup failed)", cleaned);
    }
}
