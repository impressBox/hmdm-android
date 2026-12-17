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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.util.Arrays;
import javax.crypto.Cipher;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

public class AdbKeysTest {

    private static KeyPair pair;

    @BeforeClass
    public static void generate() throws Exception {
        pair = AdbKeys.generate();
    }

    @Test
    public void publicKeyLineIsAdbsStruct() throws Exception {
        RSAPublicKey pub = (RSAPublicKey) pair.getPublic();
        String line = AdbKeys.publicKeyLine(pub, "impressbox-launcher@test");
        assertTrue(line.endsWith(" impressbox-launcher@test"));
        byte[] raw = Base64.getDecoder().decode(line.substring(0, line.indexOf(' ')));
        assertEquals(524, raw.length);
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(64, b.getInt());
        long n0inv = b.getInt() & 0xffffffffL;
        byte[] mod = new byte[256];
        b.get(mod);
        byte[] rr = new byte[256];
        b.get(rr);
        assertEquals(65537, b.getInt());
        BigInteger n = new BigInteger(1, reverse(mod));
        assertEquals(pub.getModulus(), n);
        // n0inv * n = -1 mod 2^32
        BigInteger two32 = BigInteger.ONE.shiftLeft(32);
        assertEquals(two32.subtract(BigInteger.ONE), BigInteger.valueOf(n0inv).multiply(n).mod(two32));
        // rr = (2^2048)^2 mod n
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n), new BigInteger(1, reverse(rr)));
    }

    @Test
    public void lineParsesBackToTheSameKey() throws Exception {
        RSAPublicKey pub = (RSAPublicKey) pair.getPublic();
        RSAPublicKey back = AdbKeys.parsePublicKeyLine(AdbKeys.publicKeyLine(pub, "x"));
        assertEquals(pub.getModulus(), back.getModulus());
        assertEquals(pub.getPublicExponent(), back.getPublicExponent());
    }

    @Test
    public void tokenSignatureVerifiesOnlyForTheSameToken() throws Exception {
        byte[] token = new byte[20];
        for (int i = 0; i < token.length; i++) {
            token[i] = (byte) (i * 7 + 1);
        }
        byte[] sig = AdbKeys.signToken(pair.getPrivate(), token);
        assertEquals(256, sig.length);
        assertTrue(AdbKeys.verifyToken(pair.getPublic(), token, sig));
        token[0]++;
        assertFalse(AdbKeys.verifyToken(pair.getPublic(), token, sig));
    }

    @Test
    public void signedBlockIsTheDigestInfoPrefixAndTheToken() {
        byte[] token = new byte[20];
        for (int i = 0; i < 20; i++) {
            token[i] = (byte) i;
        }
        assertEquals("3021300906052b0e03021a05000414000102030405060708090a0b0c0d0e0f10111213", hex(AdbAuth.signedBlock(token)));
        assertEquals(35, AdbAuth.signedBlock(token).length);
    }

    @Test(expected = IllegalArgumentException.class)
    public void aTokenOfTheWrongLengthIsRefused() {
        AdbAuth.signedBlock(new byte[19]);
    }

    @Test
    public void signatureEqualsAPlainSha1WithRsaSignatureOfAMessageWhoseDigestIsTheToken() throws Exception {
        byte[] message = "abc".getBytes(StandardCharsets.UTF_8);
        byte[] token = MessageDigest.getInstance("SHA-1").digest(message);
        Signature s = Signature.getInstance("SHA1withRSA");
        s.initSign(pair.getPrivate());
        s.update(message);
        assertArrayEquals(s.sign(), AdbKeys.signToken(pair.getPrivate(), token));
    }

    @Test
    public void signatureEqualsAnIndependentPkcs1Builder() throws Exception {
        byte[] token = new byte[20];
        new SecureRandom().nextBytes(token);
        RSAPrivateKey priv = (RSAPrivateKey) pair.getPrivate();
        byte[] block = AdbAuth.signedBlock(token);
        // EM = 00 01 FF..FF 00 block, then m^d mod n
        byte[] em = new byte[256];
        Arrays.fill(em, (byte) 0xff);
        em[0] = 0;
        em[1] = 1;
        em[256 - block.length - 1] = 0;
        System.arraycopy(block, 0, em, 256 - block.length, block.length);
        BigInteger sig = new BigInteger(1, em).modPow(priv.getPrivateExponent(), priv.getModulus());
        byte[] expected = new byte[256];
        byte[] raw = sig.toByteArray();
        for (int i = 0; i < raw.length && i < 256; i++) {
            expected[255 - i] = raw[raw.length - 1 - i];
        }
        assertArrayEquals(expected, AdbKeys.signToken(priv, token));
    }

    @Test
    public void signatureEqualsRsaPkcs1PaddingEncryptWithThePrivateKey() throws Exception {
        byte[] token = new byte[20];
        new SecureRandom().nextBytes(token);
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.ENCRYPT_MODE, pair.getPrivate());
        assertArrayEquals(c.doFinal(AdbAuth.signedBlock(token)), AdbKeys.signToken(pair.getPrivate(), token));
    }

    @Test
    public void anotherKeysSignatureIsNotAccepted() throws Exception {
        byte[] token = new byte[20];
        KeyPair other = AdbKeys.generate();
        assertFalse(AdbKeys.verifyToken(pair.getPublic(), token, AdbKeys.signToken(other.getPrivate(), token)));
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    private static byte[] reverse(byte[] in) {
        byte[] out = new byte[in.length];
        for (int i = 0; i < in.length; i++) {
            out[in.length - 1 - i] = in[i];
        }
        return out;
    }
}
