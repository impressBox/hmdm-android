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
package com.hmdm.launcher.impressbox;
package com.hmdm.launcher.impressbox.settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** What counts as a Wake-on-LAN key, and the parsing of the server setting "wol_settings". Pure Java. */
public final class WolKeys {

    // Names of Wake-on-LAN switches seen on Android firmwares. Matched against Settings keys, property names
    // and sysfs file names (case insensitive). "wol" only as a whole word, so e.g. "evolution" does not match;
    // "wol" is matched case-sensitively so camelCase names (wolEnable, xbhWol) match too.
    private static final Pattern WOL_NAME = Pattern.compile(
            "(?-i:(^|[^a-z])(wol|WOL)([^a-z]|$)|Wol([^a-z]|$))"
            + "|wake[_.\\- ]?on[_.\\- ]?(lan|wlan|eth|ethernet|network|net)"
            + "|wakeonlan|lan[_.\\- ]?wake|eth(ernet)?[_.\\- ]?wake|wake[_.\\- ]?(up[_.\\- ]?)?by[_.\\- ]?(lan|eth|net)"
            + "|network[_.\\- ]?standby|net[_.\\- ]?standby|magic[_.\\- ]?packet",
            Pattern.CASE_INSENSITIVE);

    private WolKeys() {}

    public static boolean looksLikeWakeOnLan(String name) {
        return name != null && WOL_NAME.matcher(name).find();
    }

    /**
     * "system:xbh_wol_enable=1; global:wake_on_lan = 1" -> {ns, key, value}. Namespace defaults to system.
     * Separators: ";", "," or new lines. Does not judge the keys: {@link SettingsAllowList} does.
     */
    public static List<String[]> parseExtraKeys(String value) {
        List<String[]> result = new ArrayList<>();
        if (value == null || value.trim().isEmpty()) {
            return result;
        }
        for (String item : value.split("[;,\\n]")) {
            item = item.trim();
            int eq = item.indexOf('=');
            if (eq <= 0 || eq == item.length() - 1) {
                continue;
            }
            String name = item.substring(0, eq).trim();
            String v = item.substring(eq + 1).trim();
            String ns = SettingsAllowList.SYSTEM;
            int colon = name.indexOf(':');
            if (colon > 0) {
                ns = name.substring(0, colon).trim().toLowerCase(Locale.US);
                name = name.substring(colon + 1).trim();
            }
            if (!SettingsAllowList.GLOBAL.equals(ns) && !SettingsAllowList.SECURE.equals(ns)
                    && !SettingsAllowList.SYSTEM.equals(ns) || name.isEmpty()) {
                continue;
            }
            result.add(new String[] {ns, name, v});
        }
        return result;
    }
}
