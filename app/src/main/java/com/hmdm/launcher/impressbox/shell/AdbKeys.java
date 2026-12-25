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

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

/**
 * The ADB-specific cryptographic steps for the launcher's key: encoding a public key the way adb does (the line of an
 * {@code adb_keys} file, "base64 name", which the Writer authorises) and signing the AUTH token with any private key
 * (on a device that is a non-exportable AndroidKeyStore key, see {@link AdbKeyHolder}). Pure Java (java.security only).
 */
public final class AdbKeys {

    public static final int KEY_BITS = 2048;
    private static final int MODULUS_BYTES = KEY_BITS / 8;
    private static final int MODULUS_WORDS = MODULUS_BYTES / 4;

    private AdbKeys() {
    }

    /** A fresh in-memory pair (tests; the launcher itself uses a key store key). */
    public static KeyPair generate() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(KEY_BITS);
        return g.generateKeyPair();
    }

    /**
     * The public key as the line of an {@code adb_keys} file: base64 of adb's 524-byte struct (word count, n0inv,
     * modulus and R^2 mod n in little endian, exponent), a space and {@code name}. No trailing newline.
     */
    public static String publicKeyLine(RSAPublicKey key, String name) {
        BigInteger n = key.getModulus();
        if (n.bitLength() != KEY_BITS) {
            throw new IllegalArgumentException("adb needs a " + KEY_BITS + "-bit key");
        }
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger inv = n.mod(r32).modInverse(r32);
        int n0inv = (int) r32.subtract(inv).longValue();
        BigInteger rr = BigInteger.ONE.shiftLeft(2 * KEY_BITS).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + MODULUS_BYTES + MODULUS_BYTES + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(MODULUS_WORDS);
        b.putInt(n0inv);
        b.put(littleEndian(n));
        b.put(littleEndian(rr));
        b.putInt(key.getPublicExponent().intValueExact());
        String text = Base64.getEncoder().encodeToString(b.array());
        return name == null || name.isEmpty() ? text : text + " " + name;
    }

    /** The public key of an adb_keys line (the name is ignored). Used by tests and by tools that check a line. */
    public static RSAPublicKey parsePublicKeyLine(String line) throws GeneralSecurityException {
        String text = line.trim();
        int space = text.indexOf(' ');
        if (space > 0) {
            text = text.substring(0, space);
        }
        byte[] raw = Base64.getDecoder().decode(text);
        if (raw.length != 4 + 4 + 2 * MODULUS_BYTES + 4) {
            throw new GeneralSecurityException("not an adb public key: " + raw.length + " bytes");
        }
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt() != MODULUS_WORDS) {
            throw new GeneralSecurityException("not a 2048-bit adb public key");
        }
        b.getInt();
        byte[] mod = new byte[MODULUS_BYTES];
        b.get(mod);
        b.position(b.position() + MODULUS_BYTES);
        int exponent = b.getInt();
        BigInteger n = new BigInteger(1, reverse(mod));
        return (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(n, BigInteger.valueOf(exponent & 0xffffffffL)));
    }

    /** The answer to an AUTH token: PKCS#1 v1.5 signature over SHA-1 DigestInfo + the 20-byte token. */
    public static byte[] signToken(PrivateKey key, byte[] token) throws GeneralSecurityException {
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initSign(key);
        s.update(AdbAuth.signedBlock(token));
        return s.sign();
    }

    /** True when {@code signature} is a valid answer to {@code token} for this public key (what adbd does). */
    public static boolean verifyToken(PublicKey key, byte[] token, byte[] signature) throws GeneralSecurityException {
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initVerify(key);
        s.update(AdbAuth.signedBlock(token));
        return s.verify(signature);
    }

    private static byte[] littleEndian(BigInteger v) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[MODULUS_BYTES];
        // be may have a leading zero byte (sign) and may be shorter than the field
        for (int i = 0; i < be.length; i++) {
            int fromEnd = be.length - 1 - i;
            if (fromEnd < MODULUS_BYTES) {
                out[fromEnd] = be[i];
            }
        }
        return out;
    }

    private static byte[] reverse(byte[] in) {
        byte[] out = new byte[in.length];
        for (int i = 0; i < in.length; i++) {
            out[in.length - 1 - i] = in[i];
        }
        return out;
    }
}
