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
package com.hmdm.launcher.impressbox.events;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Tells which top-level settings of the MDM configuration changed between two syncs without ever sending a value:
 * the launcher keeps one short hash per setting on the device and only the NAMES of the settings whose hash moved
 * go into the event. A revision (a short hash over all of them) tells two configurations apart. Pure Java.
 */
public final class ConfigFingerprints {

    private ConfigFingerprints() {
    }

    /** SHA-256 of the setting's JSON text, first 16 hex characters. Kept on the device, never sent. */
    public static String hash(String jsonText) {
        return hex(sha256(jsonText == null ? "" : jsonText), 8);
    }

    /** Names whose hash differs, appeared or disappeared, sorted. Null old = nothing to compare with: null. */
    public static List<String> changedKeys(Map<String, String> old, Map<String, String> now) {
        if (old == null) {
            return null;
        }
        TreeMap<String, Boolean> names = new TreeMap<>();
        for (Map.Entry<String, String> e : now.entrySet()) {
            if (!e.getValue().equals(old.get(e.getKey()))) {
                names.put(e.getKey(), true);
            }
        }
        for (String k : old.keySet()) {
            if (!now.containsKey(k)) {
                names.put(k, true);
            }
        }
        return new ArrayList<>(names.keySet());
    }

    /** 12 hex characters over all names and hashes in name order. */
    public static String revision(Map<String, String> now) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(now).entrySet()) {
            b.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return hex(sha256(b.toString()), 6);
    }

    /** "name=hash" lines, for the file on the device. */
    public static String serialize(Map<String, String> m) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(m).entrySet()) {
            b.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return b.toString();
    }

    /** Null when the text is empty (no earlier sync recorded). */
    public static Map<String, String> parse(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        Map<String, String> m = new TreeMap<>();
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                m.put(line.substring(0, eq), line.substring(eq + 1));
            }
        }
        return m.isEmpty() ? null : m;
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] b, int n) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < n; i++) {
            s.append(String.format("%02x", b[i] & 0xff));
        }
        return s.toString();
    }
}
