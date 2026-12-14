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
package com.impressbox.build;

import java.util.ArrayList;
import java.util.List;

/**
 * F-07: a SIGNED release must not carry the public upstream placeholders (or nothing) as its request signature,
 * library API key or VPN registrar secret. Pure Java; used by app/build.gradle and by the unit test.
 * An unsigned build (no signing key, e.g. CI without secrets) is not checked.
 */
public final class ImpressboxSecrets {

    /** The values in the upstream Headwind build.gradle, public in every clone of the project. */
    public static final String UPSTREAM_REQUEST_SIGNATURE = "changeme-C3z9vi54";
    public static final String UPSTREAM_LIBRARY_API_KEY = "changeme-8gzk321W";

    private ImpressboxSecrets() {
    }

    public static boolean isPlaceholder(String value) {
        if (value == null) {
            return true;
        }
        String v = value.trim();
        return v.isEmpty() || v.toLowerCase(java.util.Locale.ROOT).startsWith("changeme")
                || v.equals(UPSTREAM_REQUEST_SIGNATURE) || v.equals(UPSTREAM_LIBRARY_API_KEY);
    }

    /** Problems of a signed build; empty when fine or when the build is not signed. Never contains values. */
    public static List<String> problems(boolean signed, String requestSignature, String libraryApiKey,
                                        String vpnSecret) {
        List<String> out = new ArrayList<>();
        if (!signed) {
            return out;
        }
        if (isPlaceholder(requestSignature)) {
            out.add("REQUEST_SIGNATURE (impressboxRequestSignature) is missing or a placeholder");
        }
        if (isPlaceholder(libraryApiKey)) {
            out.add("LIBRARY_API_KEY (impressboxLibraryApiKey) is missing or a placeholder");
        }
        if (isPlaceholder(vpnSecret)) {
            out.add("VPN secret (impressboxVpnSecret) is missing or a placeholder");
        }
        return out;
    }
}
