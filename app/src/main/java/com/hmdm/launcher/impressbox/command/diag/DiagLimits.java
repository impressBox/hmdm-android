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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The cap on the whole output of one command (contract: 2 097 152 bytes of data). Over the cap the log sections are
 * cut first, oldest lines first; if that is not enough, the other sections lose their tail, last section first.
 */
public final class DiagLimits {

    public static final long MAX_TOTAL_BYTES = 2_097_152L;

    private DiagLimits() {
    }

    public static long total(List<DiagSection> sections) {
        long t = 0;
        for (DiagSection s : sections) {
            t += s.bytes();
        }
        return t;
    }

    /** Returns the sections so that their text adds up to at most {@code max} bytes; order and codes are kept. */
    public static List<DiagSection> fit(List<DiagSection> in, long max) {
        List<DiagSection> out = new ArrayList<>(in);
        long over = total(out) - max;
        if (over <= 0) {
            return out;
        }
        // logs first: the oldest lines are the least interesting
        String[] logs = {DiagPlan.LOGCAT_ALL, DiagPlan.LOGCAT_OWN};
        for (String name : logs) {
            for (int i = 0; i < out.size() && over > 0; i++) {
                DiagSection s = out.get(i);
                if (s.sent() && s.name.equals(name)) {
                    long before = s.bytes();
                    String cut = dropOldestLines(s.text, over);
                    out.set(i, s.cut(cut));
                    over -= before - out.get(i).bytes();
                }
            }
        }
        // then the tails of the others, from the last one
        for (int i = out.size() - 1; i >= 0 && over > 0; i--) {
            DiagSection s = out.get(i);
            if (s.sent() && s.bytes() > 0) {
                long keep = Math.max(0, s.bytes() - over);
                out.set(i, s.cut(cutBytes(s.text, keep)));
                over -= s.bytes() - out.get(i).bytes();
            }
        }
        return out;
    }

    /** Removes whole lines from the start until at least {@code bytes} bytes are gone (or all text is). */
    public static String dropOldestLines(String text, long bytes) {
        long removed = 0;
        int pos = 0;
        int n = text.length();
        while (pos < n && removed < bytes) {
            int nl = text.indexOf('\n', pos);
            int end = nl < 0 ? n : nl + 1;
            removed += text.substring(pos, end).getBytes(StandardCharsets.UTF_8).length;
            pos = end;
        }
        return text.substring(pos);
    }

    /** The longest prefix of at most {@code maxBytes} UTF-8 bytes, never inside a character. */
    public static String cutBytes(String text, long maxBytes) {
        long bytes = 0;
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            int cb = cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
            if (bytes + cb > maxBytes) {
                break;
            }
            bytes += cb;
            i += Character.charCount(cp);
        }
        return text.substring(0, i);
    }
}
