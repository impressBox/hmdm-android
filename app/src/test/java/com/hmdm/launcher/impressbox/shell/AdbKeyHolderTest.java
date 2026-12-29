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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class AdbKeyHolderTest {

    private static KeyPair pair;

    @BeforeClass
    public static void key() throws Exception {
        pair = AdbKeys.generate();
    }

    /** A key store that can be told to fail. */
    private static final class FakeBackend implements AdbKeyHolder.Backend {
        boolean exists;
        boolean failHas;
        boolean failPrivate;
        final AtomicInteger created = new AtomicInteger();

        @Override
        public boolean hasKey() throws Exception {
            if (failHas) {
                throw new IOException("keystore busy");
            }
            return exists;
        }

        @Override
        public void createKey() {
            created.incrementAndGet();
            exists = true;
        }

        @Override
        public PrivateKey privateKey() throws Exception {
            if (failPrivate) {
                throw new IOException("keystore read error");
            }
            return pair.getPrivate();
        }

        @Override
        public RSAPublicKey publicKey() {
            return (RSAPublicKey) pair.getPublic();
        }
    }

    private final AtomicLong now = new AtomicLong(1_000_000);

    @Test
    public void createsTheKeyOnlyWhenItDoesNotExist() throws Exception {
        FakeBackend b = new FakeBackend();
        AdbKeyHolder h = new AdbKeyHolder(b, "impressbox-launcher@x", now::get);
        assertNotNull(h.privateKey());
        assertEquals(1, b.created.get());
        assertTrue(h.publicKeyLine().endsWith(" impressbox-launcher@x"));
        // a second holder (a new process) finds the key and makes no new one
        AdbKeyHolder h2 = new AdbKeyHolder(b, "impressbox-launcher@x", now::get);
        assertEquals(h.publicKeyLine(), h2.publicKeyLine());
        assertEquals(1, b.created.get());
    }

    @Test
    public void publicLineIsTheUnchangedAdbFormat() throws Exception {
        AdbKeyHolder h = new AdbKeyHolder(new FakeBackend(), "n", now::get);
        assertEquals(AdbKeys.publicKeyLine((RSAPublicKey) pair.getPublic(), "n"), h.publicKeyLine());
    }

    @Test
    public void aKeystoreErrorNeverMakesANewKey() throws Exception {
        FakeBackend b = new FakeBackend();
        b.exists = true;
        b.failHas = true;
        AdbKeyHolder h = new AdbKeyHolder(b, "n", now::get);
        try {
            h.privateKey();
            fail();
        } catch (AdbKeyHolder.KeyUnavailableException e) {
            assertTrue(h.lastError().contains("keystore busy"));
        }
        assertEquals(0, b.created.get());
    }

    @Test
    public void aReadErrorOfAnExistingKeyNeverMakesANewKey() throws Exception {
        FakeBackend b = new FakeBackend();
        b.exists = true;
        b.failPrivate = true;
        AdbKeyHolder h = new AdbKeyHolder(b, "n", now::get);
        try {
            h.privateKey();
            fail();
        } catch (AdbKeyHolder.KeyUnavailableException e) {
            assertEquals(0, b.created.get());
        }
    }

    @Test
    public void theErrorIsRetriedAfterThePause() throws Exception {
        FakeBackend b = new FakeBackend();
        b.exists = true;
        b.failHas = true;
        AdbKeyHolder h = new AdbKeyHolder(b, "n", now::get);
        try {
            h.privateKey();
            fail();
        } catch (AdbKeyHolder.KeyUnavailableException e) {
            // reported
        }
        b.failHas = false;
        now.addAndGet(AdbKeyHolder.RETRY_MS - 1);
        try {
            h.privateKey();
            fail("still paused");
        } catch (AdbKeyHolder.KeyUnavailableException e) {
            assertTrue(e.getMessage().contains("retrying later"));
        }
        now.addAndGet(2);
        assertNotNull(h.privateKey());
        assertNull(h.lastError());
        assertEquals(0, b.created.get());
    }
}
