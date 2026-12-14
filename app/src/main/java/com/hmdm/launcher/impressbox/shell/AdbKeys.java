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

import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.List;

/**
 * The launcher's own ADB key: a 2048-bit RSA pair that is made on the device, kept in app-private storage and never
 * leaves it. Only the public half is shown, in the format of the {@code adb_keys} file ("base64 name"), so the Writer
 * can authorise it. Also the two ADB-specific cryptographic steps: encoding a public key the way adb does, and signing
 * the AUTH token. Pure Java (java.security only).
 */
public final class AdbKeys {

    public static final int KEY_BITS = 2048;
    private static final int MODULUS_BYTES = KEY_BITS / 8;
    private static final int MODULUS_WORDS = MODULUS_BYTES / 4;
    // DER prefix of a SHA-1 DigestInfo: adbd checks RSA_verify(NID_sha1) on the 20-byte token, so the token is signed as if it were a SHA-1 digest
    private static final byte[] SHA1_DIGEST_INFO = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a,
            0x05, 0x00, 0x04, 0x14};

    private AdbKeys() {
    }

    /** A fresh pair. */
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
        byte[] data = new byte[SHA1_DIGEST_INFO.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO, 0, data, 0, SHA1_DIGEST_INFO.length);
        System.arraycopy(token, 0, data, SHA1_DIGEST_INFO.length, token.length);
        s.update(data);
        return s.sign();
    }

    /** True when {@code signature} is a valid answer to {@code token} for this public key (what adbd does). */
    public static boolean verifyToken(PublicKey key, byte[] token, byte[] signature) throws GeneralSecurityException {
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initVerify(key);
        byte[] data = new byte[SHA1_DIGEST_INFO.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO, 0, data, 0, SHA1_DIGEST_INFO.length);
        System.arraycopy(token, 0, data, SHA1_DIGEST_INFO.length, token.length);
        s.update(data);
        return s.verify(signature);
    }

    /**
     * Keeps the pair in one file in app-private storage (two base64 lines: PKCS#8 private key, then the public key as
     * adb_keys line). The private key is never written anywhere else and never logged.
     */
    public static final class Store {
        private final File file;
        private final String name;
        private KeyPair pair;
        private String line;

        /** @param name the comment of the public key line, for example "impressbox-launcher@123456" */
        public Store(File file, String name) {
            this.file = file;
            this.name = name;
        }

        public synchronized KeyPair pair() throws GeneralSecurityException, IOException {
            load();
            return pair;
        }

        /** The adb_keys line of the public key. */
        public synchronized String publicKeyLine() throws GeneralSecurityException, IOException {
            load();
            return line;
        }

        private void load() throws GeneralSecurityException, IOException {
            if (pair != null) {
                return;
            }
            KeyPair read = read();
            if (read == null) {
                read = generate();
                write(read);
            }
            pair = read;
            line = AdbKeys.publicKeyLine((RSAPublicKey) read.getPublic(), name);
        }

        private KeyPair read() {
            try {
                if (!file.isFile()) {
                    return null;
                }
                List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
                if (lines.isEmpty()) {
                    return null;
                }
                KeyFactory kf = KeyFactory.getInstance("RSA");
                PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(lines.get(0).trim())));
                if (!(priv instanceof RSAPrivateCrtKey)) {
                    return null;
                }
                RSAPrivateCrtKey crt = (RSAPrivateCrtKey) priv;
                PublicKey pub = kf.generatePublic(new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
                return new KeyPair(pub, priv);
            } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
                // unreadable or damaged: a new key is made (the old one cannot be used anyway)
                return null;
            }
        }

        private void write(KeyPair kp) throws IOException {
            File dir = file.getAbsoluteFile().getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
                throw new IOException("cannot create the key directory");
            }
            String text = Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()) + "\n"
                    + AdbKeys.publicKeyLine((RSAPublicKey) kp.getPublic(), name) + "\n";
            File tmp = new File(file.getPath() + ".tmp");
            // owner only, before any byte of the key is written
            if (tmp.exists() && !tmp.delete()) {
                throw new IOException("cannot replace the temporary key file");
            }
            if (!tmp.createNewFile()) {
                throw new IOException("cannot create the temporary key file");
            }
            tmp.setReadable(false, false);
            tmp.setWritable(false, false);
            tmp.setReadable(true, true);
            tmp.setWritable(true, true);
            Files.write(tmp.toPath(), text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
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
