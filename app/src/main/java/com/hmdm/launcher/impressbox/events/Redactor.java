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
 * pin_code, devicePin, PIN2; not mapping, spinner, skipping), becomes "***". Text: name=value and name: value pairs with such a name
 * (the text rules know more names than the key rule: api keys, cookies, signatures, private and preshared keys),
 * credentials after any Authorization scheme word, Bearer and Basic credentials, the password inside a URL, and
 * hexdump lines of key material. String values inside event payloads go through the text rules too.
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

    /**
     * Redacts, in place, the values of secret keys in every map of the tree, and runs the text rules over every other
     * string value (nested maps and lists too).
     */
    @SuppressWarnings("unchecked")
    static void redactTree(Object node) {
        if (node instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) node).entrySet()) {
                if (isSecretKey(e.getKey())) {
                    e.setValue(MASK);
                } else if (e.getValue() instanceof String) {
                    e.setValue(redactText((String) e.getValue(), null, !isDigestKey(e.getKey())));
                } else {
                    redactTree(e.getValue());
                }
            }
        } else if (node instanceof List) {
            List<Object> list = (List<Object>) node;
            for (int i = 0; i < list.size(); i++) {
                Object o = list.get(i);
                if (o instanceof String) {
                    list.set(i, redactText((String) o));
                } else {
                    redactTree(o);
                }
            }
        }
    }

    /** Names of values that are digests on purpose (sha256 of a command, config fingerprints): not key material. */
    private static boolean isDigestKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        return k.contains("sha") || k.contains("hash") || k.contains("digest") || k.contains("checksum")
                || k.contains("fingerprint");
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
        return redactText(text, steps, true);
    }

    /** keyStrings false: the long-key rules are left out (the value of a digest field, see isDigestKey). */
    private static String redactText(String text, long[] steps, boolean keyStrings) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String s = maskPairs(text, steps);
        s = maskHexdumps(s, steps);
        s = SCHEME.matcher(s).replaceAll("$1$2" + Matcher.quoteReplacement(MASK));
        s = maskUrlPasswords(s, steps);
        return keyStrings ? KeyMasks.mask(s, steps) : s;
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
        return isShortWord(text, k, to, word, false);
    }

    /**
     * As above; strict: the word must not be followed by any letter at all (key, sig, auth: not keyCode, SIGSEGV,
     * author).
     */
    private static boolean isShortWord(String text, int k, int to, String word, boolean strict) {
        int len = word.length();
        if (k + len > to || !matchesAscii(text, k, word)) {
            return false;
        }
        boolean left = k == 0 || !isAsciiLetter(text.charAt(k - 1))
                || (text.charAt(k - 1) >= 'a' && text.charAt(k - 1) <= 'z' && isCamelStart(text, k, word));
        if (!left) {
            return false;
        }
        char next = k + len < text.length() ? text.charAt(k + len) : ' ';
        if (strict) {
            return !isAsciiLetter(next);
        }
        return !(next >= 'a' && next <= 'z');
    }

    /** word starts a camelCase word at k: a capital first letter, the rest in lower case. */
    private static boolean isCamelStart(String text, int k, String word) {
        if (text.charAt(k) != Character.toUpperCase(word.charAt(0))) {
            return false;
        }
        for (int i = 1; i < word.length(); i++) {
            if (text.charAt(k + i) != word.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** The parts (lower case) one after the other at k, optionally joined by one of _ - . ; ends at or before to. */
    private static boolean matchesSeq(String text, int k, int to, String... parts) {
        int pos = k;
        for (int i = 0; i < parts.length; i++) {
            if (i > 0 && pos < to) {
                char c = text.charAt(pos);
                if (c == '_' || c == '-' || c == '.') {
                    pos++;
                }
            }
            if (pos + parts[i].length() > to || !matchesAscii(text, pos, parts[i])) {
                return false;
            }
            pos += parts[i].length();
        }
        return true;
    }

    /**
     * 0: no secret word in text[from, to). 1: password, passphrase, passwd, secret, token, credential, signature,
     * sessionid, private/preshared key, the word pin, psk, key or sig. 2: as 1 and header-style: cookie, api key,
     * the word auth. 3: authorization (as 2, and the credential after the scheme word of
     * "authorization=Scheme credential"). The value of "Name: value" runs to the end of the line for every kind.
     */
    private static int secretKind(String text, int from, int to) {
        int kind = 0;
        for (int k = from; k < to; k++) {
            switch (lower(text.charAt(k))) {
                case 'p':
                    if (matchesAscii(text, k, "passw") && k + 5 <= to) {
                        if (matchesAscii(text, k, "password") && k + 8 <= to
                                || matchesAscii(text, k, "passwd") && k + 6 <= to) {
                            kind = Math.max(kind, 1);
                        }
                    }
                    if (matchesAscii(text, k, "passphrase") && k + 10 <= to
                            || isShortWord(text, k, to, "pin") || isShortWord(text, k, to, "psk")
                            || matchesSeq(text, k, to, "private", "key") || matchesSeq(text, k, to, "preshared", "key")
                            || matchesSeq(text, k, to, "pre", "shared", "key")) {
                        kind = Math.max(kind, 1);
                    }
                    break;
                case 's':
                    if (matchesAscii(text, k, "secret") && k + 6 <= to || matchesAscii(text, k, "signature") && k + 9 <= to
                            || matchesSeq(text, k, to, "session", "id") || isShortWord(text, k, to, "sig", true)) {
                        kind = Math.max(kind, 1);
                    }
                    break;
                case 't':
                    if (matchesAscii(text, k, "token") && k + 5 <= to) {
                        kind = Math.max(kind, 1);
                    }
                    break;
                case 'k':
                    if (isShortWord(text, k, to, "key", true)) {
                        kind = Math.max(kind, 1);
                    }
                    break;
                case 'c':
                    if (matchesAscii(text, k, "cookie") && k + 6 <= to) {
                        kind = Math.max(kind, 2);
                    }
                    if (matchesAscii(text, k, "credential") && k + 10 <= to) {
                        kind = Math.max(kind, 1);
                    }
                    break;
                case 'a':
                    if (matchesAscii(text, k, "authorization") && k + 13 <= to) {
                        return 3;
                    }
                    if (matchesSeq(text, k, to, "api", "key") || isShortWord(text, k, to, "auth", true)) {
                        kind = Math.max(kind, 2);
                    }
                    break;
                default:
                    break;
            }
        }
        return kind;
    }

    /** Index of the first line break at or after from, or the length of the text. */
    private static int lineEnd(String text, int from) {
        int e = from;
        int n = text.length();
        while (e < n && text.charAt(e) != '\n' && text.charAt(e) != '\r') {
            e++;
        }
        return e;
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
            int kind = secretKind(text, from, j);
            if (kind == 0) {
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
            char sep = text.charAt(p);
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
                    // no closing quote anywhere after this point: later attempts need not search again; the
                    // value is taken to the end of the line
                    if (c == '"') {
                        noDouble = true;
                    } else {
                        noSingle = true;
                    }
                    int e = lineEnd(text, p + 1);
                    count(steps, e - p);
                    if (e > p + 1) {
                        end = e;
                    }
                } else {
                    end = q + 1;
                    count(steps, end - p);
                }
            } else if (sep == ':') {
                // "name: value" (Authorization: Scheme credential, Cookie: a=b; c=d, password: my phrase): the value runs
                // to the end of the line, as the value may hold blanks
                int e = lineEnd(text, p);
                count(steps, e - p);
                if (e > p) {
                    end = e;
                }
                // "Bearer" or "Basic", blanks (also a line break), credential: the credential may be on the next line
                int k = matchesAscii(text, p, "bearer") ? p + 6 : matchesAscii(text, p, "basic") ? p + 5 : -1;
                if (k > 0) {
                    int v = k;
                    while (v < n && isWs(text.charAt(v))) {
                        v++;
                    }
                    int ce = v;
                    while (v > k && ce < n && !isValueEnd(text.charAt(ce))) {
                        ce++;
                    }
                    count(steps, ce - p);
                    if (v > k && ce > v && ce > end) {
                        end = ce;
                    }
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
                if (kind == 3 && end > 0 && end < n && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) {
                    // Authorization=Scheme credential: the credential after the scheme word
                    int v = end;
                    while (v < n && (text.charAt(v) == ' ' || text.charAt(v) == '\t')) {
                        v++;
                    }
                    int e = v;
                    while (e < n && !isValueEnd(text.charAt(e))) {
                        e++;
                    }
                    count(steps, e - end);
                    // a Bearer or Basic word stays for the scheme rule below, which masks the credential after it
                    if (e > v && !matchesAscii(text, v, "bearer") && !matchesAscii(text, v, "basic")) {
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
     * wpa_supplicant style key dumps: on a line with "hexdump" (hexdump(len=32): 3a b2 ..., hexdump_ascii(...)) whose
     * text before it names key material (psk, pmk, ptk, gtk, key, pass, secret, token), everything after the colon
     * is masked. One pass over the text; each line is read a constant number of times.
     */
    private static String maskHexdumps(String text, long[] steps) {
        int n = text.length();
        StringBuilder sb = null;
        int copied = 0;
        int lineStart = 0;
        int seg = 0; // start of the text not yet checked for key words on this line
        int stop = -1; // the first : or line end found by an earlier search; reused, so many "hexdump" words stay linear
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                lineStart = i + 1;
                seg = lineStart;
                i++;
                continue;
            }
            if (lower(c) == 'h' && matchesAscii(text, i, "hexdump")) {
                int colon = i + 7;
                if (stop >= colon) {
                    colon = stop;
                } else {
                    while (colon < n && text.charAt(colon) != ':' && text.charAt(colon) != '\n'
                            && text.charAt(colon) != '\r') {
                        colon++;
                    }
                    count(steps, colon - i);
                    stop = colon;
                }
                if (colon < n && text.charAt(colon) == ':' && hasKeyWord(text, seg, i)) {
                    int end = lineEnd(text, colon + 1);
                    count(steps, end - colon);
                    if (end > colon + 1) {
                        if (sb == null) {
                            sb = new StringBuilder(n);
                        }
                        sb.append(text, copied, colon + 1).append(' ').append(MASK);
                        copied = end;
                    }
                    i = end;
                    continue;
                }
                seg = i + 7;
                i += 7;
                continue;
            }
            i++;
            count(steps, 1);
        }
        if (sb == null) {
            return text;
        }
        return sb.append(text, copied, n).toString();
    }

    private static boolean hasKeyWord(String text, int from, int to) {
        for (int k = from; k < to; k++) {
            switch (lower(text.charAt(k))) {
                case 'p':
                    if (matchesAscii(text, k, "psk") || matchesAscii(text, k, "pmk") || matchesAscii(text, k, "ptk")
                            || matchesAscii(text, k, "pass")) {
                        return true;
                    }
                    break;
                case 'g':
                    if (matchesAscii(text, k, "gtk")) {
                        return true;
                    }
                    break;
                case 'k':
                    if (matchesAscii(text, k, "key")) {
                        return true;
                    }
                    break;
                case 's':
                    if (matchesAscii(text, k, "secret")) {
                        return true;
                    }
                    break;
                case 't':
                    if (matchesAscii(text, k, "token")) {
                        return true;
                    }
                    break;
                default:
                    break;
            }
        }
        return false;
    }

    /**
     * scheme://user:password@host : the password is masked, up to the last @ before the first blank that is followed
     * by a host (a password may hold @ and /). Starts from each "://", walks back over the scheme, so the work is
     * proportional to the text.
     */
    private static String maskUrlPasswords(String text, long[] steps) {
        int n = text.length();
        StringBuilder sb = null;
        int copied = 0;
        int search = 0;
        int wordFrom = -1; // the blank-free word last scanned from wordFrom to wordEnd, its last @
        int wordEnd = -1;
        int wordLastAt = -1;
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
            // user name: up to the first : / @ or blank; the password follows the colon
            int u = c + 3;
            while (u < n && !isUserEnd(text.charAt(u))) {
                u++;
            }
            if (u == c + 3 || u >= n || text.charAt(u) != ':') {
                count(steps, u - c);
                continue;
            }
            // the userinfo ends at the LAST @ before the first blank, if a host follows it (a password may hold @
            // and /). The scan to the blank is shared by the "://" that sit in the same blank-free word.
            int pw = u + 1;
            int e;
            int at;
            if (pw >= wordFrom && pw <= wordEnd) {
                e = wordEnd;
                at = wordLastAt >= pw ? wordLastAt : -1;
            } else {
                e = pw;
                at = -1;
                while (e < n && !isWs(text.charAt(e))) {
                    if (text.charAt(e) == '@') {
                        at = e;
                    }
                    e++;
                }
                count(steps, e - c);
                wordFrom = pw;
                wordEnd = e;
                wordLastAt = at;
            }
            if (at <= pw || !startsHost(text, at + 1, e)) {
                continue;
            }
            e = at;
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

    /** A host name, IPv4 address or [IPv6 address] starts at text[from] (before to). */
    private static boolean startsHost(String text, int from, int to) {
        if (from >= to) {
            return false;
        }
        char c = text.charAt(from);
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '[';
    }

    private static boolean isUserEnd(char c) {
        return c == '/' || c == ':' || c == '@' || isWs(c);
    }


}
