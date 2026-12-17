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

/** Pure helpers for logcat text: the last N lines, the since-time argument, masking of secrets. */
public final class LogcatText {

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

    /**
     * Masks everything in the text that looks like a secret: the Redactor rules (name=value pairs, credentials, URL
     * passwords, JSON web tokens, base64 and long keys). One copy of the rules, shared with the event payloads.
     */
    public static String mask(String text) {
        return Redactor.redactText(text);
    }

    /** The argument of {@code logcat -t} for "since N minutes ago": {@code MM-dd HH:mm:ss.SSS} in the device's zone. */
    public static String sinceArg(long nowMs, int minutes, TimeZone zone) {
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
        f.setTimeZone(zone);
        return f.format(new Date(nowMs - minutes * 60_000L));
    }
}
