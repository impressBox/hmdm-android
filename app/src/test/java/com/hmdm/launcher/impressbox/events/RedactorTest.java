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
        assertLinear(name, input, 200);
    }

    private static void assertLinear(String name, String input, long maxMs) {
        long[] ms = new long[1];
        long[] steps = new long[1];
        String out = timed(input, ms, steps);
        assertTrue(name + " took " + ms[0] + " ms", ms[0] < maxMs);
        assertTrue(name + " steps " + steps[0] + " for " + input.length() + " chars",
                steps[0] <= 12L * input.length() + 64);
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
        assertEquals("=== token:***", Redactor.redactText("=== token:abc ==="));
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

    /** True if sub is a subsequence of full (the characters of sub appear in full in the same order). */
    private static boolean isSubsequence(String sub, String full) {
        int j = 0;
        for (int i = 0; i < full.length() && j < sub.length(); i++) {
            if (full.charAt(i) == sub.charAt(j)) {
                j++;
            }
        }
        return j == sub.length();
    }

    @Test
    public void everythingTheOldRulesMaskedIsStillMaskedAndExtraMaskingHasItsOwnRules() {
        String[] pieces = {"password", "Password", "pin", "Pin", "PIN", "pinCode", "devicePin", "psk", "wifiPsk",
                "mapping", "spinner", "token", "secret", "authorization", "passwd", "passphrase", "x", "abc", "A1",
                "_", ".", "-", "=", ":", "=", " ", "  ", "\t", "\n", "\"", "'", ",", ";", "&", "Bearer", "bearer",
                "Basic", "abcdefgh", "://", "http", "https", "user", "@", "/", "+", "1", "\u00e9"};
        Random rnd = new Random(20261214L);
        int identical = 0;
        for (int i = 0; i < 40_000; i++) {
            StringBuilder sb = new StringBuilder();
            int len = 1 + rnd.nextInt(14);
            for (int k = 0; k < len; k++) {
                sb.append(pieces[rnd.nextInt(pieces.length)]);
            }
            String in = sb.toString();
            String old = oldRedact(in);
            String now = Redactor.redactText(in);
            // the characters the new rules leave are among those the old rules left, in the same order
            // (an @ with no host after it is the exception: the URL rule now wants a host there, review N11)
            if (in.indexOf('@') < 0) {
                assertTrue("input: [" + in + "] old [" + old + "] new [" + now + "]",
                        isSubsequence(now.replace("***", ""), old.replace("***", "")));
            }
            // without a quote, an @, a colon or an authorization name the new rules add nothing in this alphabet but
            // the key-string rules (review N11); a colon after a secret name now masks to the end of the line
            String low = in.toLowerCase(java.util.Locale.ROOT);
            if (in.indexOf('"') < 0 && in.indexOf('\'') < 0 && in.indexOf('@') < 0 && in.indexOf(':') < 0
                    && !low.contains("authorization")) {
                assertEquals("input: [" + in + "]", KeyMasks.mask(old, null), now);
                identical++;
            }
        }
        assertTrue("the identical-output branch ran " + identical + " times", identical > 5_000);
    }

    // ---- review-1b M5: names, schemes, values with spaces, unclosed quotes, URL userinfo, payload strings ----

    @Test
    public void extraCredentialNamesAreMasked() {
        for (String name : new String[]{"api_key", "apikey", "api-key", "x-api-key", "X-Api-Key", "apiKey", "key", "Key",
                "cookie", "set-cookie", "Set-Cookie", "sessionid", "session_id", "sessionId", "sig", "signature",
                "X-Amz-Signature", "X-Amz-Credential", "credential", "auth", "PrivateKey", "private_key", "PresharedKey",
                "PreSharedKey", "pre_shared_key", "wep_key0", "wep_key3", "psk"}) {
            assertEquals(name, name + "=***&next=1", Redactor.redactText(name + "=s3cr3tvalue&next=1"));
            assertEquals(name, "?" + name + "=***", Redactor.redactText("?" + name + "=abc123"));
            assertEquals(name, name + ": ***", Redactor.redactText(name + ": abc123"));
            assertEquals(name, "\"" + name + "\": ***", Redactor.redactText("\"" + name + "\": \"abc 123\""));
        }
    }

    @Test
    public void namesThatOnlyContainTheNewWordsAreKept() {
        for (String k : new String[]{"keyCode", "keyboard", "keystore", "monkey", "turkey", "design", "signal", "sigterm",
                "SIGSEGV", "author", "authority", "authentic", "KEYCODE_BACK", "keys", "authors"}) {
            assertEquals(k, k + "=5", Redactor.redactText(k + "=5"));
        }
        assertEquals("accessKey=***", Redactor.redactText("accessKey=abc"));
    }

    @Test
    public void credentialAfterAnyAuthorizationScheme() {
        assertEquals("Authorization: ***", Redactor.redactText("Authorization: Token abc123"));
        assertEquals("Authorization: ***", Redactor.redactText("Authorization: ApiKey abc123"));
        assertEquals("Authorization: ***", Redactor.redactText("Authorization: Digest username=bob, realm=x, nonce=1"));
        assertEquals("Authorization: ***", Redactor.redactText("Authorization: Negotiate YII="));
        assertEquals("Proxy-Authorization: ***", Redactor.redactText("Proxy-Authorization: Basic abc"));
        assertEquals("a Authorization: ***\nnext line", Redactor.redactText("a Authorization: Token abc\nnext line"));
        assertEquals("authorization=*** tail", Redactor.redactText("authorization=Token abc123 tail"));
        assertEquals("Authorization: ***", Redactor.redactText("Authorization: Bearer abcdefghijkl"));
    }

    @Test
    public void headerStyleValuesWithSpacesGoToTheEndOfTheLine() {
        assertEquals("Cookie: ***", Redactor.redactText("Cookie: a=b; c=d e"));
        assertEquals("I/Net: Set-Cookie: ***\nI/Net: ok", Redactor.redactText("I/Net: Set-Cookie: sid=1; Path=/\nI/Net: ok"));
        assertEquals("X-Api-Key: ***", Redactor.redactText("X-Api-Key: abc def"));
        // every secret name: the value after a colon runs to the end of the line (review N11)
        assertEquals("password: ***", Redactor.redactText("password: abc and more"));
        assertEquals("password: ***", Redactor.redactText("password: my secret phrase"));
        assertEquals("a\npassword: ***\nb", Redactor.redactText("a\npassword: x y z\nb"));
        // with = the value still ends at the first blank
        assertEquals("password=*** and more", Redactor.redactText("password=abc and more"));
    }

    @Test
    public void unclosedQuotesGoToTheEndOfTheLine() {
        assertEquals("password=***", Redactor.redactText("password=\"abc def"));
        assertEquals("token=***\nnext", Redactor.redactText("token='abc def\nnext"));
        assertEquals("pin=\"", Redactor.redactText("pin=\""));
        assertEquals("password=*** x", Redactor.redactText("password=\"a b\" x"));
    }

    @Test
    public void urlUserinfoRunsToTheLastAt() {
        assertEquals("http://user:***@host/x", Redactor.redactText("http://user:p@ss@host/x"));
        assertEquals("http://user:***@host/x", Redactor.redactText("http://user:p@s@s@host/x"));
        assertEquals("a http://user:***@host b", Redactor.redactText("a http://user:p@w@host b"));
        assertEquals("http://host/p?e=a@b", Redactor.redactText("http://host/p?e=a@b"));
        assertEquals("http://user@host/x", Redactor.redactText("http://user@host/x"));
        assertEquals("http://host:8080/x", Redactor.redactText("http://host:8080/x"));
    }

    @Test
    public void urlPasswordWithSlashIsMaskedUpToTheHost() {
        assertEquals("https://u:***@host/x", Redactor.redactText("https://u:ab/cd@host/x"));
        assertEquals("https://u:***@host:8443/x y", Redactor.redactText("https://u:a/b/c@host:8443/x y"));
        assertEquals("see https://u:***@[::1]/x", Redactor.redactText("see https://u:a/b@[::1]/x"));
        // no host after the last @: nothing is taken for a password
        assertEquals("https://u:ab/cd@ x", Redactor.redactText("https://u:ab/cd@ x"));
        assertEquals("http://host:80/a b@c", Redactor.redactText("http://host:80/a b@c"));
        // two URLs in one text, a blank between them
        assertEquals("http://a:***@h1 http://b:***@h2/p",
                Redactor.redactText("http://a:x@h1 http://b:y@h2/p"));
    }

    // ---- JWT, base64 and long keys inside redactText (review N11) ----

    private static final String JWT = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c";
    private static final String WG_KEY = "yAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=";

    @Test
    public void keyStringsAreMaskedInLogTextAndPayloads() {
        assertEquals("got *** now", Redactor.redactText("got " + JWT + " now"));
        assertEquals("peer ***", Redactor.redactText("peer " + WG_KEY));
        assertEquals("peer *** end", Redactor.redactText("peer " + WG_KEY + " end"));
        assertEquals("k *** end", Redactor.redactText("k Zm9vYmFy+Zm9vYmFyZm9vYmFyZm9vYmFy/Zm9vYmFyAB12 end"));
        assertEquals("k ***", Redactor.redactText("k Zm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyAB12Zm9vYg=="));
        assertEquals("key *** end", Redactor.redactText("key AbCdEfGh12345678AbCdEfGh12345678AbCdEfGh1234 end"));
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("reason", "rejected " + JWT);
        m.put("detail", java.util.Arrays.asList("x " + WG_KEY));
        Redactor.redactTree(m);
        assertEquals("rejected ***", m.get("reason"));
        assertEquals("x ***", ((java.util.List<?>) m.get("detail")).get(0));
    }

    @Test
    public void digestFieldsOfPayloadsAreKept() {
        String sha = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("sha256", sha);
        m.put("envelopeSha256", sha);
        m.put("note", "digest " + sha);
        Redactor.redactTree(m);
        assertEquals(sha, m.get("sha256"));
        assertEquals(sha, m.get("envelopeSha256"));
        assertEquals("digest ***", m.get("note"));
    }

    @Test
    public void ordinaryLauncherTextIsNotMasked() {
        String[] lines = {
                "Start proc 456:com.hmdm.launcher.impressbox/u0a123 for service",
                "{com.hmdm.launcher/com.hmdm.launcher.impressbox.command.diag.DiagRunner$Inner} started",
                "uuid 123e4567-e89b-12d3-a456-426614174000 session 7b1d6f0e-3c1a-4e55-9a51-0c9d2f6f4a10",
                "at 2026-12-14T10:00:00.000Z and 2026-12-14 10:00:00.123+0200 done",
                "path /data/app/~~Zx3k9A1b2C3d4E5f6G7h8I==/com.hmdm.launcher-1/base.apk",
                "path /data/user/0/com.hmdm.launcher/files/a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6.json",
                "ids 1234567890abcdef 9f86d081 a1b2c3d4e5f6 deadbeefcafe0123 version 6.39.R-local-lab.0",
                "com.google.android.apps.nexuslauncher.allapps.AllAppsContainerView$AdapterHolder.onBindViewHolder",
                "https://example.org/a/b/c/d/e/f/g/h/i/j/k/l/m/n/o/p/q/r/s/t/u/v/w/x/y/z/0/1/2/3/4/5/6/7/8/9/index.html",
                "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz and 12345678901234567890123456789012345678901234567890",
                "eyJ short eyJabc.def.ghi and eyJhbGci.short.x",
        };
        for (String line : lines) {
            assertEquals(line, Redactor.redactText(line));
        }
    }

    private static void assertKeyLinear(String name, String input) {
        assertLinear(name, input, 1000);
    }

    @Test
    public void keyRulesAreLinear() {
        int n = 1 << 20;
        for (int w = 0; w < 3; w++) { // warm-up: the steps are the linear proof, the time only a sanity bound
            Redactor.redactText(repeat("a1+-eyJabcdefgh.abcdefgh.x/", 20_000));
        }
        assertKeyLinear("jwt starts", repeat("-eyJ", n / 4));
        assertKeyLinear("jwt starts long first part", "eyJ" + repeat("a-eyJ", n / 5) + ".");
        assertKeyLinear("jwt with dots", repeat("eyJabcdefgh.", n / 12));
        assertKeyLinear("jwt shaped", repeat("eyJabcdefgh.abcdefgh.", n / 21));
        assertKeyLinear("jwt dot chain", "eyJabcdefgh" + repeat(".abcdefgh", n / 9));
        assertKeyLinear("long run letters", repeat("a", n));
        assertKeyLinear("long run letters and digits", repeat("a1", n / 2));
        assertKeyLinear("long run with plus", repeat("a1+", n / 3));
        assertKeyLinear("long run with padding", repeat("a1", n / 2) + "=");
        assertKeyLinear("slashes", repeat("a1/", n / 3));
        assertKeyLinear("runs of 39", repeat(repeat("a1", 19) + "a ", n / 40));
        assertKeyLinear("runs of 40 split by dots", repeat(repeat("a1", 20) + ".", n / 41));
        assertKeyLinear("equals after runs", repeat(repeat("a1", 20) + "=", n / 41));
        assertKeyLinear("plus and equals", repeat("+=", n / 2));
        assertKeyLinear("urls at signs", "http://u:" + repeat("a/@", n / 3));
        assertKeyLinear("urls many schemes", repeat("a://u:b", n / 7));
        assertKeyLinear("urls colon slash", repeat("a://u:/@", n / 8) + "h");
    }

    @Test
    public void keyRulesStillMaskInsideAdversarialRuns() {
        assertEquals("***", Redactor.redactText(repeat("a1", 30)));
        assertEquals("x ***", Redactor.redactText("x " + repeat("a1", 30)));
        assertEquals("-*** ***", Redactor.redactText("-" + JWT + " " + JWT));
        assertEquals("*** ***", Redactor.redactText(JWT + " " + JWT));
    }

    @Test
    public void hexdumpOfKeyMaterialIsMasked() {
        assertEquals("wpa_supplicant: PSK (from passphrase) - hexdump(len=32): ***",
                Redactor.redactText("wpa_supplicant: PSK (from passphrase) - hexdump(len=32): 3a b2 c4 d5 e6 f7"));
        assertEquals("wlan0: PMK - hexdump(len=32): ***\nnext",
                Redactor.redactText("wlan0: PMK - hexdump(len=32): 00 11 22 33\nnext"));
        assertEquals("WPA: Group Key - hexdump_ascii(len=16): ***",
                Redactor.redactText("WPA: Group Key - hexdump_ascii(len=16): 61 62 63"));
        // not key material
        String ssid = "wpa_supplicant: SSID - hexdump_ascii(len=4): 4d 79 41 50";
        assertEquals(ssid, Redactor.redactText(ssid));
        String bare = "hexdump(len=3): 01 02 03";
        assertEquals(bare, Redactor.redactText(bare));
    }

    @Test
    public void payloadStringsGoThroughTheTextRedactor() {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("reason", "GET https://u:pw@host/x?api_key=abc failed");
        m.put("pacUrl", "http://user:p@ss@proxy.example/pac");
        java.util.Map<String, Object> inner = new java.util.LinkedHashMap<>();
        inner.put("error", "token=zzz");
        inner.put("count", 3);
        m.put("nested", inner);
        java.util.List<Object> list = new java.util.ArrayList<>();
        list.add("password=xx");
        list.add("fine");
        java.util.Map<String, Object> inList = new java.util.LinkedHashMap<>();
        inList.put("msg", "Authorization: Token abc");
        list.add(inList);
        m.put("items", list);
        m.put("key", "adb_mode");
        Redactor.redactTree(m);
        assertEquals("GET https://u:***@host/x?api_key=*** failed", m.get("reason"));
        assertEquals("http://user:***@proxy.example/pac", m.get("pacUrl"));
        assertEquals("token=***", inner.get("error"));
        assertEquals(3, inner.get("count"));
        assertEquals("password=***", list.get(0));
        assertEquals("fine", list.get(1));
        assertEquals("Authorization: ***", inList.get("msg"));
        // key names keep their old rule: "key" is not a secret key name of the tree
        assertEquals("adb_mode", m.get("key"));
    }

    @Test
    public void newRulesAreLinear() {
        int n = 1 << 20;
        assertLinear("at signs", repeat("@", n));
        assertLinear("colons", repeat(":", n));
        assertLinear("quotes", repeat("\"", n));
        assertLinear("single quotes", repeat("'", n));
        assertLinear("urls with colon and at", repeat("a://u:@", n / 7));
        assertLinear("userinfo colons", repeat("a://u:", n / 6));
        assertLinear("userinfo at signs", "http://u:" + repeat("@", n));
        assertLinear("userinfo p@ss repeated", "http://u:" + repeat("p@", n / 2));
        assertLinear("authorization repeated", repeat("Authorization:", n / 14));
        assertLinear("authorization with scheme", repeat("Authorization: Token abc\n", n / 26));
        assertLinear("authorization equals", repeat("authorization=Token abc ", n / 24));
        assertLinear("authorization spaces", "Authorization=a" + repeat(" ", n));
        assertLinear("cookie lines", repeat("Cookie: a=b c\n", n / 14));
        assertLinear("api_key quotes", repeat("api_key=\"", n / 9));
        assertLinear("key words", repeat("key ", n / 4));
        assertLinear("key equals", repeat("key=", n / 4));
        assertLinear("sig words", repeat("sig:", n / 4));
        assertLinear("wep keys", repeat("wep_key0=\"", n / 10));
        assertLinear("preshared names", repeat("pre_shared_", n / 11) + "key=1");
        assertLinear("hexdump words", repeat("hexdump ", n / 8));
        assertLinear("hexdump colons", repeat("hexdump:", n / 8));
        assertLinear("hexdump then colon", repeat("hexdump ", n / 8) + ":");
        assertLinear("psk hexdump lines", repeat("PSK hexdump(len=32): 3a b2\n", n / 28));
        assertLinear("psk hexdump one line", "psk " + repeat("hexdump(len=32): 3a b2 ", n / 23));
        assertLinear("base64 text", repeat("Zm9v+/YmFy=", n / 11));
    }

    @Test
    public void newRulesStillMaskInsideAdversarialRuns() {
        assertEquals("key=*** x", Redactor.redactText("key=a=a=a x"));
        assertEquals("Authorization:***", Redactor.redactText("Authorization:Authorization:Authorization:"));
        assertEquals("api_key=***", Redactor.redactText("api_key=\"::::"));
        assertEquals("http://u:***@h", Redactor.redactText("http://u:@@@h"));
    }
}
