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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

public class AdbKeysTest {

    private static KeyPair pair;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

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
    public void storeKeepsTheKeyAcrossInstances() throws Exception {
        File f = new File(tmp.getRoot(), "adb/adbkey");
        AdbKeys.Store a = new AdbKeys.Store(f, "n");
        String line = a.publicKeyLine();
        assertTrue(f.isFile());
        AdbKeys.Store b = new AdbKeys.Store(f, "n");
        assertEquals(line, b.publicKeyLine());
        // the private half in the file is not part of the public line
        String priv = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8).get(0);
        assertFalse(line.contains(priv));
        // and it signs for the public half
        byte[] token = new byte[20];
        assertTrue(AdbKeys.verifyToken(AdbKeys.parsePublicKeyLine(line), token, AdbKeys.signToken(b.pair().getPrivate(), token)));
    }

    @Test
    public void damagedFileGivesANewKey() throws Exception {
        File f = new File(tmp.getRoot(), "adbkey");
        String first = new AdbKeys.Store(f, "n").publicKeyLine();
        Files.write(f.toPath(), "not a key\n".getBytes(StandardCharsets.UTF_8));
        String second = new AdbKeys.Store(f, "n").publicKeyLine();
        assertNotEquals(first, second);
        assertEquals(second, new AdbKeys.Store(f, "n").publicKeyLine());
    }

    private static byte[] reverse(byte[] in) {
        byte[] out = new byte[in.length];
        for (int i = 0; i < in.length; i++) {
            out[in.length - 1 - i] = in[i];
        }
        return out;
    }
}
