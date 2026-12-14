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
package com.hmdm.launcher.impressbox.identity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlayerDeviceIdTest {

    // {source, raw input, deviceId, pin}: produced by running the player's own getDeviceId/getDevicePin code under Node
    // (hmdm-parity/tools/p111/gen_vectors.js, a faithful extraction of app/android/helpers/index.ts; sha256 = node crypto)
    private static final String[][] VECTORS = {
        {"mac", "aa:bb:cc:dd:ee:ff", "VBW2M64I5XQ8N4", "Cp14hjKfXan1"},
        {"mac", "AA:BB:CC:DD:EE:FF", "VBW2M64I5XQ8N4", "Cp14hjKfXan1"},
        {"mac", "00:1a:2b:3c:4d:5e", "FZJB7WWNTA1VXM", "XZJhLG7FuQoB"},
        {"mac", "f4:5e:ab:12:34:56", "8AZJQCTIOAE9YO", "MdEhnECWtKtq"},
        {"serial", "abc123xyz", "MURH67GT97OQ3A", "00jj53fJ7ebx"},
        {"serial", "R58M30ABCDE", "IQSAO6A4R2OKB8", "Jj0KxTt4Ym4Y"},
        {"serial", "HIK-0000123", "MOOEQ122GLT4K2", "SYylOT2y1wxJ"},
        {"androidid", "9774d56d682e549c", "TGBYSPJFWAEXIZ", "AJOrtCqm32KR"},
        {"androidid", "a1b2c3d4e5f60718", "HO4AMS656HVFSN", "PCfAJ0CSidgs"},
        {"androidid", "0123456789abcdef", "5N590PMW23KMHH", "xBS0ORhWOv5w"},
        {"mac", "\u00e4\u00f6:\u00fc\u00df:\u0104\u017d", "Y6CUU29GDINUEK", "zDThvVFP9ofX"},
    };

    private static PlayerDeviceId.Seed seedOf(String source, String value) {
        if ("mac".equals(source)) {
            return PlayerDeviceId.seed(value, null, null);
        }
        if ("serial".equals(source)) {
            return PlayerDeviceId.seed(null, value, null);
        }
        return PlayerDeviceId.seed(null, null, value);
    }

    @Test
    public void vectorsMatchThePlayer() {
        for (String[] v : VECTORS) {
            PlayerDeviceId.Seed s = seedOf(v[0], v[1]);
            assertEquals(v[1], v[2], PlayerDeviceId.deviceId(s));
            assertEquals(v[1], v[3], PlayerDeviceId.pin(s));
            assertEquals(14, v[2].length());
        }
    }

    @Test
    public void seedIsUpperCased() {
        assertEquals("AA:BB:CC:DD:EE:FF", PlayerDeviceId.seed("aa:bb:cc:dd:ee:ff", null, null).value);
        assertEquals("ABC123XYZ", PlayerDeviceId.seed(null, "abc123xyz", null).value);
    }

    @Test
    public void macWinsThenSerialThenAndroidId() {
        assertEquals(PlayerDeviceId.Source.MAC, PlayerDeviceId.seed("aa:bb:cc:dd:ee:ff", "S1", "A1").source);
        assertEquals(PlayerDeviceId.Source.SERIAL, PlayerDeviceId.seed(null, "S1", "A1").source);
        assertEquals(PlayerDeviceId.Source.ANDROID_ID, PlayerDeviceId.seed(null, null, "A1").source);
    }

    @Test
    public void invalidInputsAreSkippedLikeThePlayer() {
        // placeholder and empty MAC, "unknown" and empty serial
        assertEquals(PlayerDeviceId.Source.SERIAL, PlayerDeviceId.seed("02:00:00:00:00:00", "S1", "A1").source);
        assertEquals(PlayerDeviceId.Source.SERIAL, PlayerDeviceId.seed("", "S1", "A1").source);
        assertEquals(PlayerDeviceId.Source.ANDROID_ID, PlayerDeviceId.seed("02:00:00:00:00:00", "unknown", "A1").source);
        assertEquals(PlayerDeviceId.Source.ANDROID_ID, PlayerDeviceId.seed(null, "", "A1").source);
        // the player accepts the all-zero MAC (only 02:00:... is rejected)
        assertEquals(PlayerDeviceId.Source.MAC, PlayerDeviceId.seed("00:00:00:00:00:00", "S1", "A1").source);
        // "UNKNOWN" in capitals is a valid serial for the player (case-sensitive compare)
        assertEquals(PlayerDeviceId.Source.SERIAL, PlayerDeviceId.seed(null, "UNKNOWN", "A1").source);
    }

    @Test
    public void noValidInputGivesNull() {
        assertNull(PlayerDeviceId.seed(null, null, null));
        assertNull(PlayerDeviceId.seed("02:00:00:00:00:00", "unknown", ""));
        assertNull(PlayerDeviceId.deviceId(null));
        assertNull(PlayerDeviceId.pin(null));
    }

    @Test
    public void alphabetsAreRespected() {
        for (String[] v : VECTORS) {
            for (char c : v[2].toCharArray()) {
                assertTrue(PlayerDeviceId.ID_ALPHABET.indexOf(c) >= 0);
            }
        }
    }

    @Test
    public void whatThePlayerCanReadByApiLevel() {
        assertTrue(PlayerDeviceId.playerSeesMac(28));
        assertFalse(PlayerDeviceId.playerSeesMac(29));
        assertTrue(PlayerDeviceId.playerSeesSerial(25));
        assertFalse(PlayerDeviceId.playerSeesSerial(26));
    }
}
