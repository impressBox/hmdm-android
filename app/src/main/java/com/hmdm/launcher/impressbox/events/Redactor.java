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

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Redaction rules of docs/launcher-events.json ("redaction"). Pure Java.
 *
 * Keys: the value of a key whose name contains password, passphrase, passwd, secret, token or authorization (any
 * case), or has psk, pin or pincode as one of its words (split at - _ . space, digits and camelCase: pin, pinCode,
 * pin_code, devicePin, PIN2; not mapping, spinner, skipping), becomes "***". Text: name=value and name: value pairs with such a name, Bearer and
 * Basic credentials and the password inside a URL.
 */
public final class Redactor {

    static final String MASK = "***";

    // Names matched anywhere inside a key
    private static final String[] SECRET_PARTS = {"password", "passphrase", "passwd", "secret", "token",
            "authorization"};
    // Short names matched only as a whole word of a key (a substring would hit "mapping", "spinner", "wipsk")
    private static final String[] SECRET_TOKENS = {"psk", "pin", "pincode"};
    private static final Pattern KEY_SPLIT = Pattern.compile(
            "[^A-Za-z0-9]+|(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=[0-9])|(?<=[0-9])(?=[A-Za-z])");

    private static final Pattern SCHEME = Pattern.compile("(?i)\\b(Bearer|Basic)(\\s+)[A-Za-z0-9._~+/=\\-]{6,}");

    private Redactor() {
    }

    static boolean isSecretKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        for (String w : SECRET_PARTS) {
            if (k.contains(w)) {
                return true;
            }
        }
        for (String word : KEY_SPLIT.split(key)) {
            String w = word.toLowerCase(Locale.ROOT);
            for (String t : SECRET_TOKENS) {
                if (w.equals(t)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Redacts, in place, the values of secret keys in every map of the tree. */
    @SuppressWarnings("unchecked")
    static void redactTree(Object node) {
        if (node instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) node).entrySet()) {
                if (isSecretKey(e.getKey())) {
                    e.setValue(MASK);
                } else {
                    redactTree(e.getValue());
                }
            }
        } else if (node instanceof List) {
            for (Object o : (List<Object>) node) {
                redactTree(o);
            }
        }
    }

    /**
     * Masks secrets in free text (name=value pairs, Bearer/Basic credentials, URL passwords). Linear in the length
     * of the text: the pair and URL rules are hand-written scanners, because the regular expressions they replaced
     * backtracked quadratically on one long unbroken word.
     */
    public static String redactText(String text) {
        return redactText(text, null);
    }

    /** As redactText; steps[0] (if given) is increased by the number of characters the scanners looked at. */
    static String redactText(String text, long[] steps) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String s = maskPairs(text, steps);
        s = SCHEME.matcher(s).replaceAll("$1$2" + Matcher.quoteReplacement(MASK));
        return maskUrlPasswords(s, steps);
    }

    private static boolean isNameChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '.'
                || c == '-';
    }

    private static char lower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + 32) : c;
    }

    /** word (lower case) at index k, ASCII case-insensitive. */
    private static boolean matchesAscii(String text, int k, String word) {
        if (k + word.length() > text.length()) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            if (lower(text.charAt(k + i)) != word.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * pin or psk (a 3-letter word) at k inside a name that ends at to: not inside a lower-case run (spinner,
     * mapping), but after a lower-case letter when it starts a camelCase word (devicePin), and before a capital
     * letter (pinCode).
     */
    private static boolean isShortWord(String text, int k, int to, String word) {
        if (k + 3 > to || !matchesAscii(text, k, word)) {
            return false;
        }
        boolean left = k == 0 || !isAsciiLetter(text.charAt(k - 1))
                || (text.charAt(k - 1) >= 'a' && text.charAt(k - 1) <= 'z' && text.charAt(k) == Character.toUpperCase(word.charAt(0))
                && text.charAt(k + 1) == word.charAt(1) && text.charAt(k + 2) == word.charAt(2));
        if (!left) {
            return false;
        }
        char next = k + 3 < text.length() ? text.charAt(k + 3) : ' ';
        return !(next >= 'a' && next <= 'z');
    }

    /** True if text[from, to) holds password, passphrase, passwd, secret, token, authorization, or the word pin/psk. */
    private static boolean hasSecretWord(String text, int from, int to) {
        for (int k = from; k < to; k++) {
            switch (lower(text.charAt(k))) {
                case 'p':
                    if (matchesAscii(text, k, "passw") && k + 5 <= to) {
                        if (matchesAscii(text, k, "password") && k + 8 <= to
                                || matchesAscii(text, k, "passwd") && k + 6 <= to) {
                            return true;
                        }
                    }
                    if (matchesAscii(text, k, "passphrase") && k + 10 <= to
                            || isShortWord(text, k, to, "pin") || isShortWord(text, k, to, "psk")) {
                        return true;
                    }
                    break;
                case 's':
                    if (matchesAscii(text, k, "secret") && k + 6 <= to) {
                        return true;
                    }
                    break;
                case 't':
                    if (matchesAscii(text, k, "token") && k + 5 <= to) {
                        return true;
                    }
                    break;
                case 'a':
                    if (matchesAscii(text, k, "authorization") && k + 13 <= to) {
                        return true;
                    }
                    break;
                default:
                    break;
            }
        }
        return false;
    }

    private static boolean isWs(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    private static boolean isValueEnd(char c) {
        return isWs(c) || c == ',' || c == ';' || c == '&' || c == '"' || c == '\'';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isWordChar(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '_';
    }

    private static void count(long[] steps, int n) {
        if (steps != null) {
            steps[0] += n;
        }
    }

    /**
     * name=value and name: value pairs. A name is a maximal run of [A-Za-z0-9_.-] that holds a secret word; it may be
     * followed by a quote, blanks, = or :, blanks, and a value (quoted, "Bearer x" / "Basic x", or up to the next
     * blank , ; &amp; or quote). Each character is read a constant number of times.
     */
    private static String maskPairs(String text, long[] steps) {
        int n = text.length();
        StringBuilder sb = null;
        int copied = 0;
        boolean noDouble = false;
        boolean noSingle = false;
        int i = 0;
        while (i < n) {
            if (!isNameChar(text.charAt(i))) {
                i++;
                count(steps, 1);
                continue;
            }
            int j = i + 1;
            while (j < n && isNameChar(text.charAt(j))) {
                j++;
            }
            count(steps, 2 * (j - i)); // the run is read once here and once by the keyword search
            int from = i;
            i = j;
            if (!hasSecretWord(text, from, j)) {
                continue;
            }
            int p = j;
            if (p < n && text.charAt(p) == '"') {
                p++;
            }
            while (p < n && isWs(text.charAt(p))) {
                p++;
            }
            if (p >= n || (text.charAt(p) != '=' && text.charAt(p) != ':')) {
                continue;
            }
            p++;
            while (p < n && isWs(text.charAt(p))) {
                p++;
            }
            count(steps, p - j);
            if (p >= n) {
                continue;
            }
            int end = -1;
            char c = text.charAt(p);
            if (c == '"' || c == '\'') {
                boolean none = c == '"' ? noDouble : noSingle;
                int q = none ? -1 : text.indexOf(c, p + 1);
                if (q < 0) {
                    // no closing quote anywhere after this point: later attempts need not search again
                    if (c == '"') {
                        noDouble = true;
                    } else {
                        noSingle = true;
                    }
                } else {
                    end = q + 1;
                    count(steps, end - p);
                }
            } else {
                int w = -1;
                int k = p;
                if (matchesAscii(text, p, "bearer")) {
                    k = p + 6;
                    w = 0;
                } else if (matchesAscii(text, p, "basic")) {
                    k = p + 5;
                    w = 0;
                }
                if (w == 0) {
                    int v = k;
                    while (v < n && isWs(text.charAt(v))) {
                        v++;
                    }
                    if (v > k) {
                        int e = v;
                        while (e < n && !isValueEnd(text.charAt(e))) {
                            e++;
                        }
                        if (e > v) {
                            end = e;
                        }
                    }
                    count(steps, (end > 0 ? end : v) - p);
                }
                if (end < 0) {
                    int e = p;
                    while (e < n && !isValueEnd(text.charAt(e))) {
                        e++;
                    }
                    count(steps, e - p);
                    if (e > p) {
                        end = e;
                    }
                }
            }
            if (end < 0) {
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(n);
            }
            sb.append(text, copied, p).append(MASK);
            copied = end;
            i = end;
        }
        if (sb == null) {
            return text;
        }
        return sb.append(text, copied, n).toString();
    }

    /**
     * scheme://user:password@ : the password is masked. Starts from each "://", walks back over the scheme, so the
     * work is proportional to the text.
     */
    private static String maskUrlPasswords(String text, long[] steps) {
        int n = text.length();
        StringBuilder sb = null;
        int copied = 0;
        int search = 0;
        while (true) {
            int c = text.indexOf("://", search);
            if (c < 0) {
                break;
            }
            search = c + 3;
            int r = c;
            while (r > copied && (isNameChar(text.charAt(r - 1)) && text.charAt(r - 1) != '_' || text.charAt(r - 1) == '+')) {
                r--;
            }
            count(steps, c - r + 1);
            int s = -1;
            for (int k = r; k < c; k++) {
                if (isAsciiLetter(text.charAt(k)) && (k == 0 || !isWordChar(text.charAt(k - 1)))) {
                    s = k;
                    break;
                }
            }
            if (s < 0) {
                continue;
            }
            int u = c + 3;
            while (u < n && !isUserEnd(text.charAt(u))) {
                u++;
            }
            if (u == c + 3 || u >= n || text.charAt(u) != ':') {
                count(steps, u - c);
                continue;
            }
            int pw = u + 1;
            int e = pw;
            while (e < n && !isPasswordEnd(text.charAt(e))) {
                e++;
            }
            count(steps, e - c);
            if (e == pw || e >= n || text.charAt(e) != '@') {
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(n);
            }
            sb.append(text, copied, pw).append(MASK);
            copied = e;
            search = e + 1;
        }
        if (sb == null) {
            return text;
        }
        return sb.append(text, copied, n).toString();
    }

    private static boolean isUserEnd(char c) {
        return c == '/' || c == ':' || c == '@' || isWs(c);
    }

    private static boolean isPasswordEnd(char c) {
        return c == '@' || c == '/' || isWs(c);
    }
}
