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

/**
 * The bytes the launcher signs to answer an adbd AUTH token. adbd verifies the signature as RSA PKCS#1 v1.5 over a
 * SHA-1 DigestInfo whose digest is the 20-byte token, so the signed block is the fixed DigestInfo prefix followed by the
 * token. The signing itself (NONEwithRSA with PKCS#1 padding) is done by the key, which may live in AndroidKeyStore.
 */
public final class AdbAuth {

    public static final int TOKEN_BYTES = 20;

    private static final byte[] SHA1_DIGEST_INFO = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a,
            0x05, 0x00, 0x04, 0x14};

    private AdbAuth() {
    }

    /** DigestInfo prefix + token. */
    public static byte[] signedBlock(byte[] token) {
        if (token == null || token.length != TOKEN_BYTES) {
            throw new IllegalArgumentException("an AUTH token is " + TOKEN_BYTES + " bytes");
        }
        byte[] data = new byte[SHA1_DIGEST_INFO.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO, 0, data, 0, SHA1_DIGEST_INFO.length);
        System.arraycopy(token, 0, data, SHA1_DIGEST_INFO.length, token.length);
        return data;
    }

    /** The fixed prefix, for tests. */
    static byte[] prefix() {
        return SHA1_DIGEST_INFO.clone();
    }
}
