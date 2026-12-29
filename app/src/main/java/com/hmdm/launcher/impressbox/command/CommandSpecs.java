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

package com.hmdm.launcher.impressbox.command;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Step 7 and 8: the commands that a push may carry and the shape of their arguments, as in the "commands" section of
 * docs/launcher-remote-commands.json. Shape only: Android version, privilege, limits and the setSetting allow-list
 * belong to the executor (step 9).
 */
final class CommandSpecs {

    private static final Set<String> PUSH_COMMANDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "getCapabilities", "getStatus", "reboot", "startPlayer", "restartPlayer", "adbSession", "collectDiag",
            "exec", "setSetting", "setAutoTime", "setTime", "setTimeZone", "setSystemUpdatePolicy", "wifiAdd",
            "setProxy", "setPrivateDns", "ethernetSet")));

    private static final long MILLIS_2024 = 1704067200000L;
    private static final long MILLIS_2100 = 4102444800000L;

    private CommandSpecs() {
    }

    static boolean isPushCommand(String cmd) {
        return PUSH_COMMANDS.contains(cmd);
    }

    /** Null when the arguments fit the command, otherwise the reason. */
    static String check(String cmd, JsonNode args) {
        if (args == null || !args.isObject()) {
            return "args is not an object";
        }
        Args a = new Args(args);
        switch (cmd) {
            case "getCapabilities":
            case "getStatus":
                a.allow();
                break;
            case "reboot":
                a.allow("reason");
                a.str("reason", false, 0, 200);
                break;
            case "startPlayer":
                a.allow("waitSeconds");
                a.integer("waitSeconds", false, 5, 120);
                break;
            case "restartPlayer":
                a.allow("method", "waitSeconds");
                a.oneOf("method", false, "auto", "hide", "killBackground", "forceStop");
                a.integer("waitSeconds", false, 5, 120);
                break;
            case "adbSession":
                a.allow("minutes");
                a.integer("minutes", true, 0, 120);
                break;
            case "collectDiag":
                a.allow("sections", "logcatLines", "sinceMinutes");
                a.strArray("sections", 8, "status", "packages", "storage", "network", "permissions", "logcatOwn",
                        "logcatAll", "exitReasons");
                a.integer("logcatLines", false, 100, 5000);
                a.integer("sinceMinutes", false, 1, 1440);
                break;
            case "exec":
                a.allow("command", "timeoutSeconds", "maxOutputBytes", "asRoot");
                a.str("command", true, 1, 2000);
                a.integer("timeoutSeconds", false, 1, 120);
                a.integer("maxOutputBytes", false, 1024, 262144);
                a.bool("asRoot", false);
                break;
            case "setSetting":
                a.allow("namespace", "key", "value");
                a.oneOf("namespace", true, "launcher", "global", "secure", "system");
                a.str("key", true, 1, 100);
                a.str("value", true, 0, 1000);
                break;
            case "setAutoTime":
                a.allow("enabled");
                a.bool("enabled", true);
                break;
            case "setTime":
                a.allow("epochMillis");
                a.longValue("epochMillis", true, MILLIS_2024, MILLIS_2100);
                break;
            case "setTimeZone":
                a.allow("zone");
                a.str("zone", true, 1, 64);
                break;
            case "setSystemUpdatePolicy":
                a.allow("type", "windowStart", "windowEnd");
                a.oneOf("type", true, "automatic", "windowed", "postpone", "none");
                boolean windowed = "windowed".equals(text(args, "type"));
                a.integer("windowStart", windowed, 0, 1439);
                a.integer("windowEnd", windowed, 0, 1439);
                if (!windowed) {
                    a.forbid("windowStart", "windowEnd");
                }
                break;
            case "wifiAdd":
                a.allow("ssid", "security", "passphrase", "hidden", "connect", "verifySeconds");
                a.str("ssid", true, 1, Integer.MAX_VALUE);
                if (args.has("ssid") && args.get("ssid").isTextual()
                        && args.get("ssid").asText().getBytes(StandardCharsets.UTF_8).length > 32) {
                    a.fail("ssid longer than 32 bytes");
                }
                a.oneOf("security", true, "open", "wpa2-psk", "wpa3-sae");
                boolean open = "open".equals(text(args, "security"));
                a.str("passphrase", !open, 8, 63);
                if (open) {
                    a.forbid("passphrase");
                }
                a.bool("hidden", false);
                a.bool("connect", false);
                a.integer("verifySeconds", false, 30, 300);
                break;
            case "setProxy":
                a.allow("mode", "host", "port", "exclusionList", "pacUrl", "verifySeconds");
                a.oneOf("mode", true, "none", "manual", "pac");
                String mode = text(args, "mode");
                boolean manual = "manual".equals(mode);
                boolean pac = "pac".equals(mode);
                a.str("host", manual, 1, 253);
                a.integer("port", manual, 1, 65535);
                a.strArray("exclusionList", 50, null);
                a.str("pacUrl", pac, 1, 1000);
                if (pac && args.has("pacUrl") && args.get("pacUrl").isTextual()) {
                    String u = args.get("pacUrl").asText();
                    if (!u.startsWith("http://") && !u.startsWith("https://")) {
                        a.fail("pacUrl is not http or https");
                    }
                }
                if (!manual) {
                    a.forbid("host", "port", "exclusionList");
                }
                if (!pac) {
                    a.forbid("pacUrl");
                }
                a.integer("verifySeconds", false, 30, 300);
                break;
            case "setPrivateDns":
                a.allow("mode", "host", "verifySeconds");
                a.oneOf("mode", true, "off", "opportunistic", "hostname");
                boolean hostname = "hostname".equals(text(args, "mode"));
                a.str("host", hostname, 1, 253);
                if (!hostname) {
                    a.forbid("host");
                }
                a.integer("verifySeconds", false, 30, 300);
                break;
            case "ethernetSet":
                // what the numbers mean (subnet, forbidden addresses) is netguard/EthernetRules, checked before the guard starts
                a.allow("iface", "mode", "address", "prefix", "gateway", "dns", "verifySeconds");
                a.str("iface", false, 1, 15);
                a.oneOf("mode", true, "dhcp", "static");
                boolean isStatic = "static".equals(text(args, "mode"));
                a.str("address", isStatic, 7, 15);
                a.integer("prefix", isStatic, 8, 30);
                a.str("gateway", isStatic, 7, 15);
                if (isStatic && !args.has("dns")) {
                    a.fail("missing argument dns");
                }
                a.strArray("dns", 4, null);
                if (isStatic && args.has("dns") && args.get("dns").isArray() && args.get("dns").size() < 1) {
                    a.fail("dns is empty");
                }
                if (!isStatic) {
                    a.forbid("address", "prefix", "gateway", "dns");
                }
                a.integer("verifySeconds", false, 30, 300);
                break;
            default:
                return "no argument rules for " + cmd;
        }
        return a.error;
    }

    private static String text(JsonNode args, String name) {
        JsonNode n = args.get(name);
        return n != null && n.isTextual() ? n.asText() : null;
    }

    /** Collects the first problem; later checks are skipped once one is found. */
    private static final class Args {
        final JsonNode args;
        String error;

        Args(JsonNode args) {
            this.args = args;
        }

        void fail(String why) {
            if (error == null) {
                error = why;
            }
        }

        void allow(String... names) {
            List<String> ok = Arrays.asList(names);
            Iterator<String> it = args.fieldNames();
            while (it.hasNext()) {
                String n = it.next();
                if (!ok.contains(n)) {
                    fail("unknown argument " + n);
                }
            }
        }

        void forbid(String... names) {
            for (String n : names) {
                if (args.has(n)) {
                    fail("argument " + n + " does not belong to this mode");
                }
            }
        }

        private JsonNode get(String name, boolean required) {
            JsonNode n = args.get(name);
            if (n == null) {
                if (required) {
                    fail("missing argument " + name);
                }
                return null;
            }
            return n;
        }

        void str(String name, boolean required, int min, int max) {
            JsonNode n = get(name, required);
            if (n == null) {
                return;
            }
            if (!n.isTextual()) {
                fail(name + " is not a string");
            } else if (n.asText().length() < min || n.asText().length() > max) {
                fail(name + " has a wrong length");
            }
        }

        void oneOf(String name, boolean required, String... values) {
            JsonNode n = get(name, required);
            if (n == null) {
                return;
            }
            if (!n.isTextual() || !Arrays.asList(values).contains(n.asText())) {
                fail(name + " is not one of the allowed values");
            }
        }

        void integer(String name, boolean required, long min, long max) {
            longValue(name, required, min, max);
        }

        void longValue(String name, boolean required, long min, long max) {
            JsonNode n = get(name, required);
            if (n == null) {
                return;
            }
            if (!n.isIntegralNumber() || !n.canConvertToLong()) {
                fail(name + " is not an integer");
            } else if (n.asLong() < min || n.asLong() > max) {
                fail(name + " is out of range");
            }
        }

        void bool(String name, boolean required) {
            JsonNode n = get(name, required);
            if (n != null && !n.isBoolean()) {
                fail(name + " is not a boolean");
            }
        }

        /** @param values allowed items; null = any string of 1-253 characters */
        void strArray(String name, int maxItems, String... values) {
            JsonNode n = get(name, false);
            if (n == null) {
                return;
            }
            if (!n.isArray() || n.size() > maxItems) {
                fail(name + " is not an array of at most " + maxItems + " items");
                return;
            }
            for (JsonNode item : n) {
                if (!item.isTextual() || item.asText().isEmpty() || item.asText().length() > 253
                        || (values != null && !Arrays.asList(values).contains(item.asText()))) {
                    fail(name + " has a bad item");
                    return;
                }
            }
        }
    }
}
