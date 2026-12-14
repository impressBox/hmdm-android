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

import com.hmdm.launcher.impressbox.events.Redactor;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

/** Pure helpers for logcat text: the last N lines, the since-time argument, masking of secrets. */
public final class LogcatText {

    private static final String MASK = "***";
    // header.payload.signature of a JSON web token
    private static final Pattern JWT = Pattern.compile("\\beyJ[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]*");
    // a long unbroken run of key-like characters that has both letters and digits (api keys, hex secrets); paths and
    // class names contain dots or slashes, so they are not hit
    private static final Pattern LONG_KEY = Pattern.compile("(?<![A-Za-z0-9_\\-/.])(?=[A-Za-z0-9_\\-]*[A-Za-z])"
            + "(?=[A-Za-z0-9_\\-]*[0-9])[A-Za-z0-9_\\-]{40,}(?![A-Za-z0-9_\\-/.])");

    // base64 key material (WireGuard keys: 43 characters and one =): a run of base64 characters with letters and digits
    // and either padding or a +; a run with only letters, digits, - _ and / (a path) is left to LONG_KEY above
    private static final Pattern B64_PADDED = Pattern.compile("(?<![A-Za-z0-9_\\-/.+])(?=[A-Za-z0-9_\\-/+]*[A-Za-z])"
            + "(?=[A-Za-z0-9_\\-/+]*[0-9])[A-Za-z0-9_\\-/+]{40,}={1,2}(?![A-Za-z0-9_\\-/.+=])");
    private static final Pattern B64_PLUS = Pattern.compile("(?<![A-Za-z0-9_\\-/.+])(?=[A-Za-z0-9_\\-/+]*[A-Za-z])"
            + "(?=[A-Za-z0-9_\\-/+]*[0-9])(?=[A-Za-z0-9_\\-/+]*\\+)[A-Za-z0-9_\\-/+]{40,}(?![A-Za-z0-9_\\-/.+=])");

    private LogcatText() {
    }

    /** The last {@code maxLines} lines (a missing last line end is fine; empty trailing lines are not counted). */
    public static String tail(String raw, int maxLines) {
        if (raw == null || raw.isEmpty() || maxLines <= 0) {
            return "";
        }
        int end = raw.length();
        while (end > 0 && (raw.charAt(end - 1) == '\n' || raw.charAt(end - 1) == '\r')) {
            end--;
        }
        int pos = end;
        int lines = 0;
        while (pos > 0) {
            int nl = raw.lastIndexOf('\n', pos - 1);
            lines++;
            if (lines == maxLines) {
                pos = nl + 1;
                break;
            }
            if (nl < 0) {
                pos = 0;
                break;
            }
            pos = nl;
        }
        return raw.substring(Math.max(0, pos), end) + "\n";
    }

    /** Masks everything in the text that looks like a secret: the Redactor rules, JSON web tokens, long key strings. */
    public static String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String s = Redactor.redactText(text);
        s = JWT.matcher(s).replaceAll(MASK);
        s = B64_PADDED.matcher(s).replaceAll(MASK);
        s = B64_PLUS.matcher(s).replaceAll(MASK);
        s = LONG_KEY.matcher(s).replaceAll(MASK);
        return s;
    }

    /** The argument of {@code logcat -t} for "since N minutes ago": {@code MM-dd HH:mm:ss.SSS} in the device's zone. */
    public static String sinceArg(long nowMs, int minutes, TimeZone zone) {
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
        f.setTimeZone(zone);
        return f.format(new Date(nowMs - minutes * 60_000L));
    }
}
