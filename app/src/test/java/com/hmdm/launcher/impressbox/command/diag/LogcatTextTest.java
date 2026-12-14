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

    @Test
    public void sinceArgIsTheLogcatTimeFormat() {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear();
        c.set(2026, Calendar.DECEMBER, 14, 12, 0, 0);
        assertEquals("12-14 11:30:00.000", LogcatText.sinceArg(c.getTimeInMillis(), 30, TimeZone.getTimeZone("UTC")));
        assertEquals("12-14 13:30:00.000", LogcatText.sinceArg(c.getTimeInMillis(), 30, TimeZone.getTimeZone("Etc/GMT-2")));
    }
}
