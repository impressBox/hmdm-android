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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

public class ConfigFingerprintsTest {

    private static Map<String, String> cfg(String... kv) {
        Map<String, String> m = new TreeMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], ConfigFingerprints.hash(kv[i + 1]));
        }
        return m;
    }

    @Test
    public void hashIsShortStableAndHidesTheValue() {
        String h = ConfigFingerprints.hash("\"secret-password-123\"");
        assertEquals(16, h.length());
        assertEquals(h, ConfigFingerprints.hash("\"secret-password-123\""));
        assertFalse(h.contains("secret"));
        assertNotEquals(h, ConfigFingerprints.hash("\"secret-password-124\""));
    }

    @Test
    public void changedKeysAreNamesOnlyAndSorted() {
        Map<String, String> old = cfg("timeZone", "\"A\"", "password", "\"x\"", "applications", "[1]");
        Map<String, String> now = cfg("timeZone", "\"B\"", "password", "\"x\"", "applications", "[1,2]", "kioskMode",
                "true");
        assertEquals(Arrays.asList("applications", "kioskMode", "timeZone"), ConfigFingerprints.changedKeys(old, now));
    }

    @Test
    public void removedKeysCountAndNoChangeIsEmpty() {
        Map<String, String> old = cfg("a", "1", "b", "2");
        assertEquals(Arrays.asList("b"), ConfigFingerprints.changedKeys(old, cfg("a", "1")));
        assertTrue(ConfigFingerprints.changedKeys(old, cfg("a", "1", "b", "2")).isEmpty());
    }

    @Test
    public void nothingToCompareWithIsNull() {
        assertNull(ConfigFingerprints.changedKeys(null, cfg("a", "1")));
    }

    @Test
    public void revisionFollowsTheContentNotTheOrder() {
        Map<String, String> a = cfg("a", "1", "b", "2");
        Map<String, String> b = new java.util.LinkedHashMap<>();
        b.put("b", ConfigFingerprints.hash("2"));
        b.put("a", ConfigFingerprints.hash("1"));
        assertEquals(12, ConfigFingerprints.revision(a).length());
        assertEquals(ConfigFingerprints.revision(a), ConfigFingerprints.revision(b));
        assertNotEquals(ConfigFingerprints.revision(a), ConfigFingerprints.revision(cfg("a", "1", "b", "3")));
    }

    @Test
    public void fileTextRoundTrips() {
        Map<String, String> m = cfg("a", "1", "b", "2");
        assertEquals(m, ConfigFingerprints.parse(ConfigFingerprints.serialize(m)));
        assertNull(ConfigFingerprints.parse(""));
        assertNull(ConfigFingerprints.parse(null));
        assertNull(ConfigFingerprints.parse("no equals sign"));
    }
}
