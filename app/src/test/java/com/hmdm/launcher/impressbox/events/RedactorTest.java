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
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RedactorTest {

    @Test
    public void wholeWordKeysAreMasked() {
        for (String k : new String[]{"pin", "PIN", "Pin", "pinCode", "pin_code", "pin-code", "pin.code", "pincode",
                "PINCode", "devicePin", "device_pin", "pin2", "adminPin", "psk", "wifiPsk", "wifi_psk"}) {
            assertTrue(k, Redactor.isSecretKey(k));
        }
    }

    @Test
    public void wordsThatOnlyContainPinAreKept() {
        for (String k : new String[]{"mapping", "spinner", "Mapping", "shipping", "pinned", "skipping", "typing",
                "opinion", "mapPins", "tcpsk", "pins"}) {
            // "mapPins" and "pins" are plurals, not the word pin
            assertFalse(k, Redactor.isSecretKey(k));
        }
    }

    @Test
    public void substringSecretNamesStillMatch() {
        for (String k : new String[]{"password", "adminPassword", "wifi_passphrase", "passwd", "clientSecret",
                "accessToken", "Authorization", "vpnSecretKey", "TOKEN"}) {
            assertTrue(k, Redactor.isSecretKey(k));
        }
        for (String k : new String[]{"packageName", "version", "adbMode", "stage"}) {
            assertFalse(k, Redactor.isSecretKey(k));
        }
    }

    @Test
    public void treeMasksPinKeysAndKeepsMappingAndSpinner() {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("pinCode", "1234");
        m.put("pin_code", "5678");
        m.put("pin", 42);
        m.put("mapping", "a=b");
        m.put("spinner", "visible");
        java.util.Map<String, Object> inner = new java.util.LinkedHashMap<>();
        inner.put("devicePin", "9");
        inner.put("spinner", "x");
        m.put("inner", inner);
        Redactor.redactTree(m);
        assertEquals("***", m.get("pinCode"));
        assertEquals("***", m.get("pin_code"));
        assertEquals("***", m.get("pin"));
        assertEquals("a=b", m.get("mapping"));
        assertEquals("visible", m.get("spinner"));
        assertEquals("***", inner.get("devicePin"));
        assertEquals("x", inner.get("spinner"));
    }

    @Test
    public void textPairsFollowTheSameRule() {
        assertEquals("pin=*** next", Redactor.redactText("pin=1234 next"));
        assertEquals("pinCode: ***", Redactor.redactText("pinCode: 1234"));
        assertEquals("pin_code=***", Redactor.redactText("pin_code=1234"));
        assertEquals("devicePin=***", Redactor.redactText("devicePin=1234"));
        assertEquals("mapping=abc", Redactor.redactText("mapping=abc"));
        assertEquals("spinner: open", Redactor.redactText("spinner: open"));
        assertEquals("password=***", Redactor.redactText("password=hunter2"));
    }
}
