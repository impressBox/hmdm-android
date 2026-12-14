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
package com.hmdm.launcher.impressbox.shell;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Which commands {@code exec} may run: the whole command line has to match one anchored pattern, otherwise it is
 * refused. Same shape as the allow-list of the ADB jump host (docs/adb-jump-host.md section 10): two tiers, {@code read}
 * (questions) and {@code act} (stop or start the player, a key event). Pure Java.
 *
 * Before any pattern is tried, a command with a shell metacharacter, a control character or a non-ASCII character is
 * refused: {@code ; & | $ ` < > ( ) \ " '} and line breaks. (The impress-bot allow-list checked only a prefix and let
 * {@code &&} chains through; here no prefix is ever enough.)
 *
 * Not allowed at all, whatever the pattern list says: {@code settings put}, {@code pm install/uninstall/clear},
 * {@code reboot}, {@code rm}, {@code su}, file transfer. Reboot and settings have signed launcher commands of their own.
 */
public final class ExecAllowList {

    public enum Tier { READ, ACT }

    public static final class Decision {
        public final boolean allowed;
        public final Tier tier;
        /** Why not, when refused. Empty when allowed. */
        public final String reason;

        Decision(boolean allowed, Tier tier, String reason) {
            this.allowed = allowed;
            this.tier = tier;
            this.reason = reason;
        }
    }

    private static final String FORBIDDEN = ";&|$`<>()\\\"'";
    private static final String PKG = "[A-Za-z][A-Za-z0-9_.]*";

    private static final String[] READ = {
            "getprop(?: [A-Za-z0-9_.\\-]+)?",
            "dumpsys [A-Za-z0-9_.]+",
            "logcat -d(?: -v (?:threadtime|time|brief))? -t (?:[1-9][0-9]{0,2}|[1-4][0-9]{3}|5000)",
            "pm list packages(?: -[3dse])?",
            "pm path " + PKG,
            "ps -A",
            "df(?: -h)?",
            "ip (?:addr|route)",
            "ping -c [1-5] [A-Za-z0-9][A-Za-z0-9.\\-]{0,252}",
            "settings get (?:global|secure|system) [A-Za-z0-9_.]+",
            "cat /proc/(?:meminfo|uptime|loadavg|net/dev)",
            "wm size",
            "uptime",
            "date",
    };

    private final List<Pattern> read = new ArrayList<>();
    private final List<Pattern> act = new ArrayList<>();

    /**
     * @param playerPackage the player of the configuration (never an argument of the command); null or not a package
     *                      name means no {@code act} command that names a package
     */
    public ExecAllowList(String playerPackage) {
        for (String p : READ) {
            read.add(Pattern.compile(p));
        }
        if (playerPackage != null && playerPackage.matches(PKG)) {
            String q = Pattern.quote(playerPackage);
            act.add(Pattern.compile("am force-stop " + q));
            act.add(Pattern.compile("am start -n " + q + "/[A-Za-z0-9_.]+"));
        }
        act.add(Pattern.compile("input keyevent [0-9]{1,3}"));
    }

    public Decision check(String command) {
        if (command == null || command.isEmpty()) {
            return refuse("the command is empty");
        }
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (c < 0x20 || c > 0x7e) {
                return refuse("the command has a control or non-ASCII character");
            }
            if (FORBIDDEN.indexOf(c) >= 0) {
                return refuse("the command has the character " + c);
            }
        }
        for (Pattern p : read) {
            if (p.matcher(command).matches()) {
                return new Decision(true, Tier.READ, "");
            }
        }
        for (Pattern p : act) {
            if (p.matcher(command).matches()) {
                return new Decision(true, Tier.ACT, "");
            }
        }
        return refuse("the command is not on the allow-list");
    }

    private static Decision refuse(String reason) {
        return new Decision(false, null, reason);
    }
}
