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

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;

/**
 * The launcher's ADB key in AndroidKeyStore: RSA 2048, signing only, no digest (NONEwithRSA) with PKCS#1 padding. The
 * private half cannot be exported; only a signature leaves the key store.
 */
public final class AndroidKeyStoreBackend implements AdbKeyHolder.Backend {

    static final String PROVIDER = "AndroidKeyStore";
    static final String ALIAS = "impressbox_adb_key";

    private KeyStore store() throws Exception {
        KeyStore ks = KeyStore.getInstance(PROVIDER);
        ks.load(null);
        return ks;
    }

    @Override
    public boolean hasKey() throws Exception {
        return store().containsAlias(ALIAS);
    }

    @Override
    public void createKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER);
        g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setKeySize(AdbKeys.KEY_BITS)
                .setDigests(KeyProperties.DIGEST_NONE)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .build());
        g.generateKeyPair();
    }

    @Override
    public PrivateKey privateKey() throws Exception {
        return (PrivateKey) store().getKey(ALIAS, null);
    }

    @Override
    public RSAPublicKey publicKey() throws Exception {
        PublicKey pub = store().getCertificate(ALIAS).getPublicKey();
        if (pub instanceof RSAPublicKey) {
            return (RSAPublicKey) pub;
        }
        return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(pub.getEncoded()));
    }
}
