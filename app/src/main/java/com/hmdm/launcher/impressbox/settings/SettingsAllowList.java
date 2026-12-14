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

package com.hmdm.launcher.impressbox.settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The one list of settings the launcher may write on the server's word: the {@code setSetting} command and the
 * "wol_settings" launcher setting of WakeOnLanKeeper (audit F-21) both ask {@link #decide} first. Pure Java, no
 * Android imports; {@link SettingsWriter} does the writing.
 *
 * Every entry: namespace, key, value rule, least Android version, and which route may write it:
 * <ul>
 * <li>device owner API ({@code setGlobalSetting}, {@code setSecureSetting}, {@code setSystemSetting}): the keys the
 * DevicePolicyManager documents for the owner; {@code dpmSdk} is the first Android version where the owner may set the
 * key (0 = never, the owner API refuses it);</li>
 * <li>WRITE_SECURE_SETTINGS (granted by the Writer, level L1): any global or secure key, and system keys;</li>
 * <li>WRITE_SETTINGS app op (Settings.System.canWrite): system keys only.</li>
 * </ul>
 * A key that no route can reach is NEEDS_PRIVILEGE, not an attempt.
 *
 * Wake-on-LAN keys have no fixed names (vendors differ), so for source WOL a key is allowed when its name looks like
 * Wake-on-LAN ({@link WolKeys}) and the value is a short plain token; nothing else.
 */
public final class SettingsAllowList {

    public static final String LAUNCHER = "launcher";
    public static final String GLOBAL = "global";
    public static final String SECURE = "secure";
    public static final String SYSTEM = "system";

    /** Who asks: the signed command, or the Wake-on-LAN feature (server setting wol_settings and its own scan). */
    public enum Source { COMMAND, WOL }

    public enum Verdict {
        ALLOW,
        /** Not on the list (or not a namespace this source may use). Command code REFUSED. */
        NOT_LISTED,
        /** On the never list (settings that have their own command or are dangerous). Command code REFUSED. */
        NEVER,
        /** The value does not fit the rule. Command code BAD_ARGUMENT. */
        BAD_VALUE,
        /** The Android version is too old. Command code UNSUPPORTED. */
        UNSUPPORTED,
        /** No route can write the key on this device. Command code NEEDS_PRIVILEGE. */
        NEEDS_PRIVILEGE
    }

    /** How a value may be written, tried in the order of {@link Decision#routes}. */
    public enum Route { LAUNCHER_PREFERENCE, DEVICE_OWNER_API, WRITE_SECURE_SETTINGS, WRITE_SETTINGS }

    /** What the device can do, read by the Android glue. */
    public static final class Caps {
        public final int sdk;
        public final boolean deviceOwner;
        public final boolean writeSecureSettings;
        /** Settings.System.canWrite (the WRITE_SETTINGS app op). */
        public final boolean canWriteSystem;

        public Caps(int sdk, boolean deviceOwner, boolean writeSecureSettings, boolean canWriteSystem) {
            this.sdk = sdk;
            this.deviceOwner = deviceOwner;
            this.writeSecureSettings = writeSecureSettings;
            this.canWriteSystem = canWriteSystem;
        }
    }

    public static final class Decision {
        public final Verdict verdict;
        public final String namespace;
        public final String key;
        /** The value to write (trimmed). */
        public final String value;
        public final List<Route> routes;
        /** Short stable sentence for the result message and the refusal event. */
        public final String reason;

        Decision(Verdict verdict, String namespace, String key, String value, List<Route> routes, String reason) {
            this.verdict = verdict;
            this.namespace = namespace;
            this.key = key;
            this.value = value;
            this.routes = Collections.unmodifiableList(routes);
            this.reason = reason;
        }

        public boolean allowed() {
            return verdict == Verdict.ALLOW;
        }
    }

    /** One listed key. */
    public static final class Entry {
        public final String namespace;
        public final String key;
        public final ValueRule rule;
        public final int minSdk;
        /** First Android version where the device owner API may set it, 0 = never. */
        public final int dpmSdk;
        /** Command contract level: NONE (launcher key), L0 (owner API) or L1 (needs WRITE_SECURE_SETTINGS). */
        public final String level;

        Entry(String namespace, String key, ValueRule rule, int minSdk, int dpmSdk) {
            this.namespace = namespace;
            this.key = key;
            this.rule = rule;
            this.minSdk = minSdk;
            this.dpmSdk = dpmSdk;
            this.level = LAUNCHER.equals(namespace) ? "none" : dpmSdk > 0 ? "L0" : "L1";
        }
    }

    /** Value rules. {@link #check} returns null when the value fits, else the reason. */
    public abstract static class ValueRule {
        public abstract String check(String value);

        public abstract String describe();

        static ValueRule oneOf(final String... values) {
            return new ValueRule() {
                @Override
                public String check(String v) {
                    for (String s : values) {
                        if (s.equals(v)) {
                            return null;
                        }
                    }
                    return "value must be one of " + describe();
                }

                @Override
                public String describe() {
                    StringBuilder b = new StringBuilder();
                    for (String s : values) {
                        b.append(b.length() == 0 ? "" : " | ").append(s);
                    }
                    return b.toString();
                }
            };
        }

        static ValueRule intRange(final long lo, final long hi) {
            return new ValueRule() {
                @Override
                public String check(String v) {
                    if (!v.matches("0|[1-9][0-9]{0,18}")) {
                        return "value must be a whole number " + describe();
                    }
                    try {
                        long n = Long.parseLong(v);
                        return n >= lo && n <= hi ? null : "value must be in " + describe();
                    } catch (NumberFormatException e) {
                        return "value must be in " + describe();
                    }
                }

                @Override
                public String describe() {
                    return lo + "-" + hi;
                }
            };
        }

        static ValueRule host() {
            final Pattern p = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?");
            return new ValueRule() {
                @Override
                public String check(String v) {
                    return v.length() <= 253 && p.matcher(v).matches() ? null : "value must be a host name";
                }

                @Override
                public String describe() {
                    return "host name, at most 253 characters";
                }
            };
        }
    }

    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();

    private static void add(String ns, String key, ValueRule rule, int minSdk, int dpmSdk) {
        ENTRIES.put(ns + ":" + key, new Entry(ns, key, rule, minSdk, dpmSdk));
    }

    static {
        // Launcher keys: no Android privilege. The launcher's gates (remote_shell, adb_*, elk_*) are NOT here, see LAUNCHER_GATES
        add(LAUNCHER, "first_aid_mode", ValueRule.oneOf("off", "observe", "act"), 26, 0);
        // Global: the owner may set these (DevicePolicyManager.setGlobalSetting)
        add(GLOBAL, "stay_on_while_plugged_in", ValueRule.intRange(0, 7), 26, 23);
        add(GLOBAL, "wifi_sleep_policy", ValueRule.oneOf("0", "1", "2"), 26, 23);
        add(GLOBAL, "auto_time", ValueRule.oneOf("0", "1"), 26, 23);
        add(GLOBAL, "auto_time_zone", ValueRule.oneOf("0", "1"), 26, 23);
        add(GLOBAL, "ntp_server", ValueRule.host(), 26, 0);
        // Secure
        add(SECURE, "screensaver_enabled", ValueRule.oneOf("0", "1"), 26, 0);
        // System: the owner may set screen keys from Android 9 (setSystemSetting)
        add(SYSTEM, "screen_off_timeout", ValueRule.intRange(15000, 2147483647L), 28, 28);
        add(SYSTEM, "screen_brightness", ValueRule.intRange(0, 255), 28, 28);
        add(SYSTEM, "screen_brightness_mode", ValueRule.oneOf("0", "1"), 28, 28);
    }

    /**
     * Keys that no source may write, even when the name looks like Wake-on-LAN: they have their own command, or the
     * launcher decides them (adb_mode and AdbPolicy, proxy, private DNS, always-on VPN, installs from unknown sources).
     */
    private static final Set<String> NEVER_KEYS = new HashSet<>(Arrays.asList(
            "adb_enabled", "install_non_market_apps", "development_settings_enabled",
            "verifier_verify_adb_installs", "package_verifier_enable", "package_verifier_user_consent",
            "device_provisioned", "user_setup_complete", "remote_shell", "http_proxy",
            "default_input_method", "enabled_input_methods", "accessibility_enabled",
            "enabled_accessibility_services", "enabled_notification_listeners", "mock_location",
            "airplane_mode_on", "usb_mass_storage_enabled"));

    /**
     * The launcher's own gates: they come only from the launcher settings of the HMDM configuration, never from a
     * command or from wol_settings. Anything starting with adb_ is a gate too.
     */
    private static final Set<String> LAUNCHER_GATES = new HashSet<>(Arrays.asList(
            "remote_shell", "adb_mode", "adb_deadman", "elk_enabled", "elk_debug", "wol_enabled", "wol_settings"));

    private static final String[] NEVER_PREFIXES = {"adb_", "private_dns_", "global_http_proxy", "always_on_vpn",
            "install_non_market"};

    private static final Pattern WOL_VALUE = Pattern.compile("[A-Za-z0-9_.\\-]{1,64}");
    private static final Pattern KEY_SHAPE = Pattern.compile("[A-Za-z0-9_.\\-]{1,100}");

    private SettingsAllowList() {}

    public static Entry entry(String namespace, String key) {
        return ENTRIES.get(namespace + ":" + key);
    }

    /** All listed keys, in the order of the contract. */
    public static List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<>(ENTRIES.values()));
    }

    public static boolean isNever(String key) {
        if (key == null) {
            return true;
        }
        String k = key.toLowerCase(Locale.ROOT);
        if (NEVER_KEYS.contains(k)) {
            return true;
        }
        for (String p : NEVER_PREFIXES) {
            if (k.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** Asks whether {@code source} may write {@code value} to {@code namespace:key} on a device with {@code caps}. */
    public static Decision decide(Source source, String namespace, String key, String value, Caps caps) {
        String ns = namespace == null ? "" : namespace.trim().toLowerCase(Locale.ROOT);
        String k = key == null ? "" : key.trim();
        String v = value == null ? "" : value.trim();
        List<Route> none = new ArrayList<>();
        if (!KEY_SHAPE.matcher(k).matches()) {
            return new Decision(Verdict.NOT_LISTED, ns, k, v, none, "not a settings key");
        }
        if (isNever(k) || LAUNCHER_GATES.contains(k.toLowerCase(Locale.ROOT))) {
            return new Decision(Verdict.NEVER, ns, k, v, none, k + " is never written here (own command, fixed, or a launcher gate set by the configuration only)");
        }
        if (source == Source.WOL) {
            return decideWol(ns, k, v, caps);
        }
        Entry e = entry(ns, k);
        if (e == null) {
            return new Decision(Verdict.NOT_LISTED, ns, k, v, none, ns + ":" + k + " is not on the allow-list");
        }
        String bad = e.rule.check(v);
        if (bad != null) {
            return new Decision(Verdict.BAD_VALUE, ns, k, v, none, bad);
        }
        if (caps.sdk < e.minSdk) {
            return new Decision(Verdict.UNSUPPORTED, ns, k, v, none, ns + ":" + k + " needs Android SDK " + e.minSdk);
        }
        if (LAUNCHER.equals(ns)) {
            return new Decision(Verdict.ALLOW, ns, k, v, one(Route.LAUNCHER_PREFERENCE), "launcher setting");
        }
        List<Route> routes = new ArrayList<>();
        if (e.dpmSdk > 0 && caps.deviceOwner && caps.sdk >= e.dpmSdk) {
            routes.add(Route.DEVICE_OWNER_API);
        }
        if (caps.writeSecureSettings) {
            routes.add(Route.WRITE_SECURE_SETTINGS);
        }
        return finish(ns, k, v, routes);
    }

    private static Decision decideWol(String ns, String k, String v, Caps caps) {
        List<Route> none = new ArrayList<>();
        if (!GLOBAL.equals(ns) && !SECURE.equals(ns) && !SYSTEM.equals(ns)) {
            return new Decision(Verdict.NOT_LISTED, ns, k, v, none, "Wake-on-LAN keys live in global, secure or system");
        }
        if (!WolKeys.looksLikeWakeOnLan(k)) {
            return new Decision(Verdict.NOT_LISTED, ns, k, v, none, ns + ":" + k + " does not look like a Wake-on-LAN key");
        }
        if (!WOL_VALUE.matcher(v).matches()) {
            return new Decision(Verdict.BAD_VALUE, ns, k, v, none, "value must be a short plain token");
        }
        List<Route> routes = new ArrayList<>();
        // The owner API refuses most keys with a SecurityException; the writer then goes on to the next route
        if (caps.deviceOwner && (!SYSTEM.equals(ns) || caps.sdk >= 28)) {
            routes.add(Route.DEVICE_OWNER_API);
        }
        if (SYSTEM.equals(ns) && caps.canWriteSystem) {
            routes.add(Route.WRITE_SETTINGS);
        }
        if (caps.writeSecureSettings) {
            routes.add(Route.WRITE_SECURE_SETTINGS);
        }
        return finish(ns, k, v, routes);
    }

    private static Decision finish(String ns, String k, String v, List<Route> routes) {
        if (routes.isEmpty()) {
            return new Decision(Verdict.NEEDS_PRIVILEGE, ns, k, v, routes,
                    ns + ":" + k + " needs the device owner API or WRITE_SECURE_SETTINGS");
        }
        return new Decision(Verdict.ALLOW, ns, k, v, routes, "allowed");
    }

    private static List<Route> one(Route r) {
        List<Route> l = new ArrayList<>();
        l.add(r);
        return l;
    }

    /**
     * True when the HMDM configuration sets this key itself (the configuration wins, a command would be undone at the
     * next sync): brightness and timeout fields of the configuration.
     */
    public static boolean managedByConfig(String namespace, String key, Boolean autoBrightness, Integer brightness,
                                          Boolean manageTimeout) {
        if (!SYSTEM.equals(namespace)) {
            return false;
        }
        switch (key) {
            case "screen_brightness_mode":
                return autoBrightness != null;
            case "screen_brightness":
                return brightness != null;
            case "screen_off_timeout":
                return Boolean.TRUE.equals(manageTimeout);
            default:
                return false;
        }
    }
}
