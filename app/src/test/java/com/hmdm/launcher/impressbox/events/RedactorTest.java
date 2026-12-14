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

import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    // ---- linear time (P3.6b) ----

    private static String repeat(String unit, int times) {
        StringBuilder sb = new StringBuilder(unit.length() * times);
        for (int i = 0; i < times; i++) {
            sb.append(unit);
        }
        return sb.toString();
    }

    /** Runs redactText, returns the elapsed milliseconds in ms[0] and the scanner steps in steps[0]. */
    private static String timed(String input, long[] ms, long[] steps) {
        long t0 = System.nanoTime();
        String out = Redactor.redactText(input, steps);
        ms[0] = (System.nanoTime() - t0) / 1_000_000;
        return out;
    }

    private static void assertLinear(String name, String input) {
        long[] ms = new long[1];
        long[] steps = new long[1];
        String out = timed(input, ms, steps);
        assertTrue(name + " took " + ms[0] + " ms", ms[0] < 200);
        assertTrue(name + " steps " + steps[0] + " for " + input.length() + " chars",
                steps[0] <= 8L * input.length() + 64);
        assertEquals(name + " output differs from the plain result", Redactor.redactText(input), out);
    }

    @Test
    public void oneMegabyteWordIsFast() {
        String word = repeat("abcdefghij", 100_000); // 1 MB, no separators
        assertLinear("word", word);
        assertEquals(word, Redactor.redactText(word));
    }

    @Test
    public void oneMegabyteWordWithSecretNameIsFast() {
        String word = repeat("abcdefghij", 100_000);
        assertLinear("name without separator", "password" + word);
        assertLinear("name with value", "password=" + word);
        String out = Redactor.redactText("x " + word + "token=" + word + " tail");
        assertEquals("x " + word + "token=*** tail", out);
    }

    @Test
    public void adversarialInputsAreLinear() {
        int n = 1 << 20;
        assertLinear("equals run", repeat("=", n));
        assertLinear("a=a=a=", repeat("a=", n / 2));
        assertLinear("a:a:a:", repeat("a:", n / 2));
        assertLinear("dotted", repeat("a.", n / 2));
        assertLinear("secret=secret=", repeat("secret=", n / 7));
        assertLinear("long key name", repeat("pass", n / 4) + "=1");
        assertLinear("key name chain", repeat("password", n / 8) + "word=1");
        assertLinear("quotes", repeat("token=\"", n / 7));
        assertLinear("single quotes", repeat("token='", n / 7));
        assertLinear("pairs with unterminated quote", repeat("pin=\"a ", n / 7));
        assertLinear("bearer spaces", "token=Bearer" + repeat(" ", n));
        assertLinear("bearer repeated", repeat("token=Bearer  ", n / 14));
        assertLinear("spaces", repeat(" ", n) + "pin");
        assertLinear("scheme runs", repeat("a://", n / 4));
        assertLinear("urls", repeat("http://u:p@h ", n / 13));
        assertLinear("url without password", "http://" + repeat("a", n));
        assertLinear("bearer scheme", repeat("Bearer ", n / 7));
    }

    @Test
    public void adversarialInputsStillMask() {
        assertEquals("a=a=a password=*** z", Redactor.redactText("a=a=a password=hunter2 z"));
        assertEquals("=== token:*** ===", Redactor.redactText("=== token:abc ==="));
        assertEquals("password=***", Redactor.redactText("password=password=password"));
        assertEquals("a.b.password=*** x", Redactor.redactText("a.b.password=x x"));
        assertEquals("my-long_secret.key = ***", Redactor.redactText("my-long_secret.key = v1"));
        assertEquals("token=***", Redactor.redactText("token=Bearer"));
        assertEquals("authorization: ***", Redactor.redactText("authorization: Bearer abcdefghijkl"));
        assertEquals("password=*** x", Redactor.redactText("password=\"a b c\" x"));
        assertEquals("password=***", Redactor.redactText("password='a b'"));
        assertEquals("see http://user:***@host/p", Redactor.redactText("see http://user:pw@host/p"));
        assertEquals("not a url http://user@host", Redactor.redactText("not a url http://user@host"));
    }

    // ---- reference: the regular expressions this scanner replaced ----

    private static final Pattern OLD_PAIR;
    private static final Pattern OLD_SCHEME = Pattern.compile("(?i)\\b(Bearer|Basic)(\\s+)[A-Za-z0-9._~+/=\\-]{6,}");
    private static final Pattern OLD_URL = Pattern.compile("(?i)(\\b[a-z][a-z0-9+.\\-]*://[^/\\s:@]+:)[^@/\\s]+@");

    static {
        String pin = "(?:(?<![A-Za-z])pin|(?-i:(?<=[a-z])Pin))(?:(?![A-Za-z])|(?-i:(?=[A-Z])))";
        String psk = "(?:(?<![A-Za-z])psk|(?-i:(?<=[a-z])Psk))(?:(?![A-Za-z])|(?-i:(?=[A-Z])))";
        OLD_PAIR = Pattern.compile(
                "(?i)([A-Za-z0-9_.\\-]*(?:password|passphrase|passwd|secret|token|authorization|" + pin + "|" + psk
                        + ")[A-Za-z0-9_.\\-]*"
                        + "\"?\\s*[=:]\\s*)(\"[^\"]*\"|'[^']*'|(?:Bearer|Basic)\\s+[^\\s,;&\"']+|[^\\s,;&\"']+)");
    }

    private static String oldRedact(String text) {
        Matcher m = OLD_PAIR.matcher(text);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(text, last, m.start(2)).append("***");
            last = m.end(2);
        }
        sb.append(text, last, text.length());
        String s = sb.toString();
        s = OLD_SCHEME.matcher(s).replaceAll("$1$2" + Matcher.quoteReplacement("***"));
        return OLD_URL.matcher(s).replaceAll("$1" + Matcher.quoteReplacement("***") + "@");
    }

    @Test
    public void scannerGivesTheSameResultAsTheOldRegularExpressions() {
        String[] pieces = {"password", "Password", "pin", "Pin", "PIN", "pinCode", "devicePin", "psk", "wifiPsk",
                "mapping", "spinner", "token", "secret", "authorization", "passwd", "passphrase", "x", "abc", "A1",
                "_", ".", "-", "=", ":", "=", " ", "  ", "\t", "\n", "\"", "'", ",", ";", "&", "Bearer", "bearer",
                "Basic", "abcdefgh", "://", "http", "https", "user", "@", "/", "+", "1", "é"};
        Random rnd = new Random(20261214L);
        for (int i = 0; i < 40_000; i++) {
            StringBuilder sb = new StringBuilder();
            int len = 1 + rnd.nextInt(14);
            for (int k = 0; k < len; k++) {
                sb.append(pieces[rnd.nextInt(pieces.length)]);
            }
            String in = sb.toString();
            assertEquals("input: [" + in + "]", oldRedact(in), Redactor.redactText(in));
        }
    }
}
