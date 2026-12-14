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
 * Keys: the value of a key whose name contains password, passphrase, passwd, psk, secret, token, pin or
 * authorization (any case) becomes "***". Text: name=value and name: value pairs with such a name, Bearer and
 * Basic credentials and the password inside a URL.
 */
final class Redactor {

    static final String MASK = "***";

    private static final String[] SECRET_WORDS = {"password", "passphrase", "passwd", "psk", "secret", "token", "pin",
            "authorization"};

    private static final Pattern PAIR = Pattern.compile(
            "(?i)([A-Za-z0-9_.\\-]*(?:password|passphrase|passwd|psk|secret|token|authorization|(?<![A-Za-z])pin(?![A-Za-z]))[A-Za-z0-9_.\\-]*"
                    + "\"?\\s*[=:]\\s*)(\"[^\"]*\"|'[^']*'|(?:Bearer|Basic)\\s+[^\\s,;&\"']+|[^\\s,;&\"']+)");
    private static final Pattern SCHEME = Pattern.compile("(?i)\\b(Bearer|Basic)(\\s+)[A-Za-z0-9._~+/=\\-]{6,}");
    private static final Pattern URL_PASSWORD = Pattern.compile("(?i)(\\b[a-z][a-z0-9+.\\-]*://[^/\\s:@]+:)[^@/\\s]+@");

    private Redactor() {
    }

    static boolean isSecretKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        for (String w : SECRET_WORDS) {
            if (k.contains(w)) {
                return true;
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

    static String redactText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String s = replaceGroup(PAIR, text, 2);
        s = SCHEME.matcher(s).replaceAll("$1$2" + Matcher.quoteReplacement(MASK));
        s = URL_PASSWORD.matcher(s).replaceAll("$1" + Matcher.quoteReplacement(MASK) + "@");
        return s;
    }

    private static String replaceGroup(Pattern p, String text, int maskGroup) {
        Matcher m = p.matcher(text);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(text, last, m.start(maskGroup)).append(MASK);
            last = m.end(maskGroup);
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }
}
