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

/**
 * Key-like strings in free text: JSON web tokens, base64 key material (WireGuard keys) and long unbroken
 * letter-and-digit runs (API keys, hex secrets). Part of {@link Redactor#redactText}, so launcher log lines, event
 * payload strings and diag logcat all use one copy of the rules. Pure Java.
 *
 * Hand-written scanners, linear in the length of the text (the regular expressions they replaced re-scanned a long
 * run from every start). Ordinary text is left alone: package and class names, paths and URLs hold dots or slashes
 * between short parts, UUIDs, ISO times and hex ids are shorter than {@link #MIN_RUN} characters, and a run needs
 * both letters and digits.
 */
final class KeyMasks {

    /** Shortest run taken for a key (a WireGuard key has 43 characters before its padding). */
    static final int MIN_RUN = 40;

    private KeyMasks() {
    }

    static String mask(String text, long[] steps) {
        String s = maskJwt(text, steps);
        return maskKeys(s, steps);
    }

    private static void count(long[] steps, long n) {
        if (steps != null) {
            steps[0] += n;
        }
    }

    /** [A-Za-z0-9_-] */
    private static boolean isL(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
    }

    /** [A-Za-z0-9_\-/+] */
    private static boolean isS(char c) {
        return isL(c) || c == '/' || c == '+';
    }

    private static boolean isWord(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    private static boolean isLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static int lEnd(String text, int from) {
        int e = from;
        int n = text.length();
        while (e < n && isL(text.charAt(e))) {
            e++;
        }
        return e;
    }

    /** eyJ... . ... . ...: header and payload of at least 8 characters each, any signature. */
    private static String maskJwt(String text, long[] steps) {
        int n = text.length();
        int p = text.indexOf("eyJ");
        if (p < 0) {
            count(steps, n);
            return text;
        }
        StringBuilder sb = null;
        int copied = 0;
        int runFrom = -1; // the first segment run last measured: [runFrom, runEnd)
        int runEnd = -1;
        int failedDot = -1; // a dot after which the rest did not fit; every later start in the same run fails too
        int i = 0;
        while (p >= 0) {
            count(steps, p - i + 1);
            i = p + 1;
            if (p > 0 && isWord(text.charAt(p - 1))) {
                p = text.indexOf("eyJ", i);
                continue;
            }
            int from = p + 3;
            if (from < runFrom || from > runEnd || runFrom < 0) {
                runFrom = from;
                runEnd = lEnd(text, from);
                count(steps, runEnd - from + 1);
            }
            int q = runEnd;
            if (q < n && text.charAt(q) == '.' && q - from >= 8 && q != failedDot) {
                int r = lEnd(text, q + 1);
                count(steps, r - q);
                if (r - (q + 1) >= 8 && r < n && text.charAt(r) == '.') {
                    int e = lEnd(text, r + 1);
                    count(steps, e - r);
                    if (sb == null) {
                        sb = new StringBuilder(n);
                    }
                    sb.append(text, copied, p).append(Redactor.MASK);
                    copied = e;
                    i = e;
                    p = text.indexOf("eyJ", i);
                    continue;
                }
                failedDot = q;
            }
            p = text.indexOf("eyJ", i);
        }
        count(steps, n - i);
        if (sb == null) {
            return text;
        }
        return sb.append(text, copied, n).toString();
    }

    /** Base64 keys (with = padding, or with a +) and long letter-and-digit runs. */
    private static String maskKeys(String text, long[] steps) {
        int n = text.length();
        StringBuilder sb = null;
        int copied = 0;
        int i = 0;
        while (i < n) {
            if (!isS(text.charAt(i))) {
                i++;
                count(steps, 1);
                continue;
            }
            int j = i + 1;
            while (j < n && isS(text.charAt(j))) {
                j++;
            }
            count(steps, j - i);
            if (j - i < MIN_RUN) {
                i = j;
                continue;
            }
            count(steps, j - i);
            boolean letter = false;
            boolean digit = false;
            boolean plus = false;
            for (int k = i; k < j; k++) {
                char c = text.charAt(k);
                letter |= isLetter(c);
                digit |= isDigit(c);
                plus |= c == '+';
            }
            char prev = i > 0 ? text.charAt(i - 1) : 0;
            char next = j < n ? text.charAt(j) : 0;
            int maskEnd = -1;
            if (letter && digit && prev != '.') {
                if (next == '=') {
                    int k = j;
                    while (k < n && k - j < 3 && text.charAt(k) == '=') {
                        k++;
                    }
                    int pad = k - j;
                    char after = k < n ? text.charAt(k) : 0;
                    if (pad <= 2 && !isS(after) && after != '.' && after != '=') {
                        maskEnd = k;
                    }
                } else if (plus && next != '.') {
                    maskEnd = j;
                }
            }
            if (maskEnd > 0) {
                if (sb == null) {
                    sb = new StringBuilder(n);
                }
                sb.append(text, copied, i).append(Redactor.MASK);
                copied = maskEnd;
                i = maskEnd;
                continue;
            }
            // letter-and-digit runs without / and + inside this run, not touching a slash or a dot
            count(steps, j - i);
            int a = i;
            while (a < j) {
                if (!isL(text.charAt(a))) {
                    a++;
                    continue;
                }
                int b = a;
                boolean l2 = false;
                boolean d2 = false;
                while (b < j && isL(text.charAt(b))) {
                    char c = text.charAt(b);
                    l2 |= isLetter(c);
                    d2 |= isDigit(c);
                    b++;
                }
                if (b - a >= MIN_RUN && l2 && d2) {
                    char before = a > 0 ? text.charAt(a - 1) : 0;
                    char behind = b < n ? text.charAt(b) : 0;
                    if (before != '/' && before != '.' && behind != '/' && behind != '.') {
                        if (sb == null) {
                            sb = new StringBuilder(n);
                        }
                        sb.append(text, copied, a).append(Redactor.MASK);
                        copied = b;
                    }
                }
                a = b;
            }
            i = j;
        }
        if (sb == null) {
            return text;
        }
        return sb.append(text, copied, n).toString();
    }
}
