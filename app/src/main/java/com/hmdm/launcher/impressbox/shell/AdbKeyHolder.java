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

import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.function.LongSupplier;

/**
 * Hands out the launcher's ADB key from a backend (AndroidKeyStore on a device). A key is created only when the backend
 * says there is none; any other failure is kept as an error, reported, and retried after a pause, never answered with a
 * new key (a new key is not in adbd's adb_keys). Pure Java; the backend and the clock are given.
 */
public final class AdbKeyHolder {

    /** Where the key lives. */
    public interface Backend {
        /** True when the key exists. An exception means "could not find out", not "absent". */
        boolean hasKey() throws Exception;

        /** Makes the key; called only after {@link #hasKey()} answered false. */
        void createKey() throws Exception;

        PrivateKey privateKey() throws Exception;

        RSAPublicKey publicKey() throws Exception;
    }

    /** The key cannot be had now. */
    public static final class KeyUnavailableException extends Exception {
        KeyUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final long RETRY_MS = 60_000;

    private final Backend backend;
    private final String name;
    private final LongSupplier clock;
    private PrivateKey priv;
    private String line;
    private long retryAtMs;
    private String lastError;

    /** @param name the comment of the public key line, for example "impressbox-launcher@com.example" */
    public AdbKeyHolder(Backend backend, String name, LongSupplier clockMs) {
        this.backend = backend;
        this.name = name;
        this.clock = clockMs;
    }

    public synchronized PrivateKey privateKey() throws KeyUnavailableException {
        load();
        return priv;
    }

    /** The adb_keys line of the public key. */
    public synchronized String publicKeyLine() throws KeyUnavailableException {
        load();
        return line;
    }

    /** The last error, null when the key was found. */
    public synchronized String lastError() {
        return lastError;
    }

    private void load() throws KeyUnavailableException {
        if (priv != null) {
            return;
        }
        long now = clock.getAsLong();
        if (lastError != null && now < retryAtMs && now >= retryAtMs - RETRY_MS) {
            throw new KeyUnavailableException("key unavailable, retrying later: " + lastError, null);
        }
        try {
            if (!backend.hasKey()) {
                backend.createKey();
            }
            PrivateKey p = backend.privateKey();
            RSAPublicKey pub = backend.publicKey();
            if (p == null || pub == null) {
                throw new IllegalStateException("the key store returned no key");
            }
            line = AdbKeys.publicKeyLine(pub, name);
            priv = p;
            lastError = null;
        } catch (Exception e) {
            lastError = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
            retryAtMs = now + RETRY_MS;
            throw new KeyUnavailableException("key unavailable: " + lastError, e);
        }
    }
}
