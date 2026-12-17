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

package com.hmdm.launcher.impressbox.command.diag;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;

public class LogcatTextTest {

    @Test
    public void tailKeepsTheLastLines() {
        assertEquals("c\nd\n", LogcatText.tail("a\nb\nc\nd\n", 2));
        assertEquals("a\nb\nc\nd\n", LogcatText.tail("a\nb\nc\nd\n", 10));
        assertEquals("d\n", LogcatText.tail("a\nb\nc\nd", 1));
        assertEquals("", LogcatText.tail("", 5));
        assertEquals("", LogcatText.tail(null, 5));
    }

    @Test
    public void trailingEmptyLinesAreNotCounted() {
        assertEquals("b\nc\n", LogcatText.tail("a\nb\nc\n\n\n", 2));
    }

    @Test
    public void passwordsTokensAndCredentialsAreMasked() {
        String m = LogcatText.mask("12-14 10:00:00.000 I/X: login password=hunter2 ok\n"
                + "I/Net: Authorization: Bearer abc.def.ghijkl\n"
                + "I/Net: url https://user:s3cret@host/path\n"
                + "I/X: pin=1234 token: xyz987\n");
        assertFalse(m, m.contains("hunter2"));
        assertFalse(m, m.contains("ghijkl"));
        assertFalse(m, m.contains("s3cret"));
        assertFalse(m, m.contains("1234"));
        assertFalse(m, m.contains("xyz987"));
        assertTrue(m, m.contains("password=***"));
        assertTrue(m, m.contains("https://user:***@host/path"));
    }

    @Test
    public void jsonWebTokensAndLongKeysAreMasked() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c";
        assertEquals("got *** now", LogcatText.mask("got " + jwt + " now"));
        assertEquals("key *** end", LogcatText.mask("key AbCdEfGh12345678AbCdEfGh12345678AbCdEfGh1234 end"));
    }

    @Test
    public void ordinaryLinesAreLeftAlone() {
        String line = "12-14 10:00:00.000  123  456 I Launcher: com.hmdm.launcher.impressbox.command.diag.DiagRunner "
                + "mapping=5 spinner=3 abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz /data/user/0/com.hmdm.launcher/files/"
                + "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6.json\n";
        assertEquals(line, LogcatText.mask(line));
    }

    private static final String WG_KEY = "yAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=";

    @Test
    public void wireGuardKeysAndOtherBase64KeysAreMasked() {
        assertEquals(44, WG_KEY.length());
        assertEquals("peer ***", LogcatText.mask("peer " + WG_KEY));
        assertEquals("peer *** end", LogcatText.mask("peer " + WG_KEY + " end"));
        assertEquals("PrivateKey = ***", LogcatText.mask("PrivateKey = " + WG_KEY));
        assertEquals("PresharedKey=***", LogcatText.mask("PresharedKey=" + WG_KEY));
        assertEquals("wg: ***\n", LogcatText.mask("wg: " + WG_KEY + "\n"));
        // a key with / and + and no padding
        String plus = "Zm9vYmFy+Zm9vYmFyZm9vYmFyZm9vYmFy/Zm9vYmFyAB12";
        assertEquals("k *** end", LogcatText.mask("k " + plus + " end"));
        // padding with two =
        String two = "Zm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyAB12Zm9vYg==";
        assertEquals("k ***", LogcatText.mask("k " + two));
    }

    @Test
    public void ordinaryLogTextIsNotMasked() {
        String[] lines = {
                "12-14 10:00:00.000  123  456 I ActivityManager: Start proc 456:com.hmdm.launcher.impressbox/u0a123 for service",
                "I/X: {com.hmdm.launcher/com.hmdm.launcher.impressbox.command.diag.DiagRunner$Inner} started",
                "I/X: uuid 123e4567-e89b-12d3-a456-426614174000 session 7b1d6f0e-3c1a-4e55-9a51-0c9d2f6f4a10",
                "I/X: at 2026-12-14T10:00:00.000Z and 2026-12-14 10:00:00.123+0200 done",
                "I/X: path /data/app/~~Zx3k9A1b2C3d4E5f6G7h8I==/com.hmdm.launcher-1/base.apk",
                "I/X: path /storage/emulated/0/Android/media/screenshots/image0001/thumbnails/frame0002/original",
                "I/X: path /data/user/0/com.hmdm.launcher/files/a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6.json",
                "I/X: keyCode=4 keyboard=us keystore=ok monkey=1 design=wide signal=3 SIGSEGV=11 author=bob authority=x",
                "I/X: com.google.android.apps.nexuslauncher.allapps.AllAppsContainerView$AdapterHolder.onBindViewHolder",
                "I/X: https://example.org/a/b/c/d/e/f/g/h/i/j/k/l/m/n/o/p/q/r/s/t/u/v/w/x/y/z/0/1/2/3/4/5/6/7/8/9/index.html",
                "I/X: sha 1234567890abcdef.json 2.1.21-zilvaras.9 app-impressbox-debug-2.1.21-zilvaras.9.apk",
        };
        for (String line : lines) {
            assertEquals(line, LogcatText.mask(line));
        }
    }

    @Test
    public void extraSecretsInLogLinesAreMasked() {
        String m = LogcatText.mask("I/Net: GET /v1/x?api_key=abc123&X-Amz-Signature=ffee00&sessionid=9 ok\n"
                + "I/Net: Authorization: Token abc123 def456\n"
                + "I/Net: Cookie: sid=abc; other=1\n"
                + "I/Net: url http://user:p@ss@host/x\n"
                + "I/wpa: PSK (from passphrase) - hexdump(len=32): 3a b2 c4 d5\n");
        for (String secret : new String[]{"abc123", "ffee00", "def456", "sid=abc", "p@ss", "3a b2"}) {
            assertFalse(secret + " in " + m, m.contains(secret));
        }
        assertTrue(m, m.contains("api_key=***&X-Amz-Signature=***&sessionid=*** ok"));
    }

    @Test
    public void base64RunsAreLinear() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 100_000; i++) {
            sb.append("Zm9v+/YmFy=");
        }
        String[] inputs = {sb.toString(), "a" + sb.toString().replace("=", ""), repeat("+", 1 << 20),
                repeat("/", 1 << 20), repeat("=", 1 << 20), repeat("A1", 1 << 19) + "=", repeat("a/1+", 1 << 18)};
        for (String in : inputs) {
            long t0 = System.nanoTime();
            LogcatText.mask(in);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertTrue("took " + ms + " ms", ms < 3000);
        }
    }

    private static String repeat(String unit, int times) {
        StringBuilder sb = new StringBuilder(unit.length() * times);
        for (int i = 0; i < times; i++) {
            sb.append(unit);
        }
        return sb.toString();
    }

    @Test
    public void sinceArgIsTheLogcatTimeFormat() {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear();
        c.set(2026, Calendar.DECEMBER, 14, 12, 0, 0);
        assertEquals("12-14 11:30:00.000", LogcatText.sinceArg(c.getTimeInMillis(), 30, TimeZone.getTimeZone("UTC")));
        assertEquals("12-14 13:30:00.000", LogcatText.sinceArg(c.getTimeInMillis(), 30, TimeZone.getTimeZone("Etc/GMT-2")));
    }
}
