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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Caps;
import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Decision;
import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Route;
import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Source;
import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Verdict;

import org.junit.Test;

import java.io.File;
import java.util.Arrays;
import java.util.Iterator;

public class SettingsAllowListTest {

    private static final Caps OWNER_30 = new Caps(30, true, false, false);
    private static final Caps OWNER_WSS_30 = new Caps(30, true, true, false);
    private static final Caps OWNER_26 = new Caps(26, true, false, false);
    private static final Caps NOBODY_30 = new Caps(30, false, false, false);

    private static Decision cmd(String ns, String key, String value, Caps caps) {
        return SettingsAllowList.decide(Source.COMMAND, ns, key, value, caps);
    }

    /** first_aid_mode is read from the server configuration only, so a signed command must not write it (it would be inert). */
    @Test
    public void firstAidModeIsNotWritableByCommand() {
        for (Caps c : new Caps[] {OWNER_30, OWNER_WSS_30, NOBODY_30}) {
            for (String ns : new String[] {"launcher", "global", "secure", "system"}) {
                assertEquals(Verdict.NEVER, cmd(ns, "first_aid_mode", "act", c).verdict);
                assertEquals(Verdict.NEVER, cmd(ns, "first_aid_mode", "observe", c).verdict);
            }
        }
        assertTrue("no launcher namespace entry is left", SettingsAllowList.entry("launcher", "first_aid_mode") == null);
    }

    /** The launcher's gates come only from the HMDM configuration: no namespace, no source, no privilege opens them. */
    @Test
    public void launcherGatesCanNeverBeChanged() {
        String[] gates = {"remote_shell", "local_shell_auto", "adb_deadman", "adb_mode", "elk_enabled", "elk_debug", "wol_enabled",
                "wol_settings", "first_aid_mode", "ADB_MODE", "adb_enabled", "adb_tcp_port", "adb_anything"};
        Caps[] all = {OWNER_30, OWNER_WSS_30, OWNER_26, NOBODY_30, new Caps(34, true, true, true)};
        for (String g : gates) {
            for (String ns : new String[] {"launcher", "global", "secure", "system"}) {
                for (Caps c : all) {
                    for (String v : new String[] {"on", "off", "true", "false", "1", "0", "keep", "on_demand"}) {
                        assertEquals(g + " " + ns, Verdict.NEVER, cmd(ns, g, v, c).verdict);
                        assertFalse(g + " " + ns, SettingsAllowList.decide(Source.WOL, ns, g, v, c).allowed());
                    }
                }
            }
        }
        for (SettingsAllowList.Entry e : SettingsAllowList.entries()) {
            assertFalse(e.key, e.key.startsWith("adb_") || e.key.equals("remote_shell") || e.key.equals("elk_enabled"));
        }
    }

    @Test
    public void otherLauncherKeysAreRefused() {
        assertEquals(Verdict.NOT_LISTED, cmd("launcher", "kiosk_exit_code", "1", OWNER_30).verdict);
        assertEquals(Verdict.NOT_LISTED, cmd("launcher", "vpn_config", "x", OWNER_30).verdict);
    }

    @Test
    public void adbEnabledAndInstallNonMarketAreNeverWritten() {
        for (String ns : new String[] {"global", "secure", "system"}) {
            assertEquals(Verdict.NEVER, cmd(ns, "adb_enabled", "1", OWNER_WSS_30).verdict);
            assertEquals(Verdict.NEVER, cmd(ns, "install_non_market_apps", "1", OWNER_WSS_30).verdict);
            assertEquals(Verdict.NEVER, cmd(ns, "adb_wifi_enabled", "1", OWNER_WSS_30).verdict);
            assertEquals(Verdict.NEVER, cmd(ns, "private_dns_mode", "off", OWNER_WSS_30).verdict);
            assertEquals(Verdict.NEVER, cmd(ns, "global_http_proxy_host", "x", OWNER_WSS_30).verdict);
            assertEquals(Verdict.NEVER, cmd(ns, "development_settings_enabled", "1", OWNER_WSS_30).verdict);
        }
        // the same keys through the Wake-on-LAN door
        assertFalse(SettingsAllowList.decide(Source.WOL, "global", "adb_enabled", "1", OWNER_WSS_30).allowed());
        assertFalse(SettingsAllowList.decide(Source.WOL, "secure", "install_non_market_apps", "1", OWNER_WSS_30).allowed());
        assertFalse(SettingsAllowList.decide(Source.WOL, "global", "adb_wake_on_lan", "1", OWNER_WSS_30).allowed());
    }

    @Test
    public void unknownKeysAndNamespacesAreRefused() {
        assertEquals(Verdict.NOT_LISTED, cmd("global", "wifi_on", "0", OWNER_WSS_30).verdict);
        assertEquals(Verdict.NOT_LISTED, cmd("secure", "screen_off_timeout", "60000", OWNER_WSS_30).verdict);
        assertEquals(Verdict.NOT_LISTED, cmd("root", "x", "1", OWNER_WSS_30).verdict);
        assertEquals(Verdict.NOT_LISTED, cmd("system", "../x", "1", OWNER_WSS_30).verdict);
        assertEquals(Verdict.NOT_LISTED, cmd("system", "", "1", OWNER_WSS_30).verdict);
        assertEquals(Verdict.NOT_LISTED, cmd("system", null, "1", OWNER_WSS_30).verdict);
    }

    @Test
    public void stayOnWhilePluggedInUsesTheOwnerApi() {
        Decision d = cmd("global", "stay_on_while_plugged_in", "7", OWNER_30);
        assertEquals(Verdict.ALLOW, d.verdict);
        assertEquals(Arrays.asList(Route.DEVICE_OWNER_API), d.routes);
        assertEquals(Verdict.ALLOW, cmd("global", "stay_on_while_plugged_in", "0", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("global", "stay_on_while_plugged_in", "8", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("global", "stay_on_while_plugged_in", "-1", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("global", "stay_on_while_plugged_in", "on", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("global", "stay_on_while_plugged_in", "", OWNER_30).verdict);
        // with WRITE_SECURE_SETTINGS the second route is there as a fallback
        assertEquals(Arrays.asList(Route.DEVICE_OWNER_API, Route.WRITE_SECURE_SETTINGS),
                cmd("global", "stay_on_while_plugged_in", "3", OWNER_WSS_30).routes);
        // without the owner API, only WRITE_SECURE_SETTINGS
        assertEquals(Arrays.asList(Route.WRITE_SECURE_SETTINGS),
                cmd("global", "stay_on_while_plugged_in", "3", new Caps(30, false, true, false)).routes);
        assertEquals(Verdict.NEEDS_PRIVILEGE, cmd("global", "stay_on_while_plugged_in", "3", NOBODY_30).verdict);
    }

    @Test
    public void autoTimeAndWifiSleepPolicy() {
        assertEquals(Verdict.ALLOW, cmd("global", "auto_time", "1", OWNER_30).verdict);
        assertEquals(Verdict.ALLOW, cmd("global", "auto_time_zone", "0", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("global", "auto_time", "true", OWNER_30).verdict);
        assertEquals(Verdict.ALLOW, cmd("global", "wifi_sleep_policy", "2", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("global", "wifi_sleep_policy", "3", OWNER_30).verdict);
    }

    @Test
    public void screenKeysAreSdk28AndUpOnTheOwnerApi() {
        Decision d = cmd("system", "screen_off_timeout", "600000", OWNER_30);
        assertEquals(Verdict.ALLOW, d.verdict);
        assertEquals(Arrays.asList(Route.DEVICE_OWNER_API), d.routes);
        assertEquals(Verdict.BAD_VALUE, cmd("system", "screen_off_timeout", "14999", OWNER_30).verdict);
        assertEquals(Verdict.ALLOW, cmd("system", "screen_off_timeout", "15000", OWNER_30).verdict);
        assertEquals(Verdict.ALLOW, cmd("system", "screen_off_timeout", "2147483647", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("system", "screen_off_timeout", "2147483648", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("system", "screen_off_timeout", "99999999999999999999999", OWNER_30).verdict);
        assertEquals(Verdict.UNSUPPORTED, cmd("system", "screen_off_timeout", "60000", OWNER_26).verdict);
        assertEquals(Verdict.ALLOW, cmd("system", "screen_brightness", "255", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("system", "screen_brightness", "256", OWNER_30).verdict);
        assertEquals(Verdict.ALLOW, cmd("system", "screen_brightness_mode", "1", OWNER_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("system", "screen_brightness_mode", "2", OWNER_30).verdict);
        assertEquals(Verdict.NEEDS_PRIVILEGE, cmd("system", "screen_off_timeout", "60000", NOBODY_30).verdict);
    }

    @Test
    public void keysOutsideTheOwnerApiNeedWriteSecureSettings() {
        assertEquals(Verdict.NEEDS_PRIVILEGE, cmd("global", "ntp_server", "time.example.org", OWNER_30).verdict);
        Decision d = cmd("global", "ntp_server", "time.example.org", OWNER_WSS_30);
        assertEquals(Verdict.ALLOW, d.verdict);
        assertEquals(Arrays.asList(Route.WRITE_SECURE_SETTINGS), d.routes);
        assertEquals(Verdict.BAD_VALUE, cmd("global", "ntp_server", "bad host!", OWNER_WSS_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("global", "ntp_server", "", OWNER_WSS_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("global", "ntp_server", "-x.org", OWNER_WSS_30).verdict);
        assertEquals(Verdict.NEEDS_PRIVILEGE, cmd("secure", "screensaver_enabled", "0", OWNER_30).verdict);
        assertEquals(Verdict.ALLOW, cmd("secure", "screensaver_enabled", "0", OWNER_WSS_30).verdict);
        assertEquals(Verdict.BAD_VALUE, cmd("secure", "screensaver_enabled", "2", OWNER_WSS_30).verdict);
    }

    @Test
    public void valueIsTrimmedAndNamespaceIsCaseInsensitive() {
        Decision d = cmd("GLOBAL", "stay_on_while_plugged_in", " 3 ", OWNER_30);
        assertEquals(Verdict.ALLOW, d.verdict);
        assertEquals("3", d.value);
        assertEquals("global", d.namespace);
    }

    @Test
    public void managedByConfigFollowsTheConfigurationFields() {
        assertTrue(SettingsAllowList.managedByConfig("system", "screen_off_timeout", null, null, true));
        assertFalse(SettingsAllowList.managedByConfig("system", "screen_off_timeout", null, null, false));
        assertFalse(SettingsAllowList.managedByConfig("system", "screen_off_timeout", null, null, null));
        assertTrue(SettingsAllowList.managedByConfig("system", "screen_brightness_mode", false, null, null));
        assertFalse(SettingsAllowList.managedByConfig("system", "screen_brightness_mode", null, 5, null));
        assertTrue(SettingsAllowList.managedByConfig("system", "screen_brightness", null, 100, null));
        assertFalse(SettingsAllowList.managedByConfig("global", "stay_on_while_plugged_in", true, 1, true));
    }

    /** The JSON contract and the compiled list say the same: every key, level and minimum Android version. */
    @Test
    public void contractAndListAgree() throws Exception {
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        while (dir != null && !new File(dir, "docs/launcher-remote-commands.json").isFile()) {
            dir = dir.getParentFile();
        }
        JsonNode list = new ObjectMapper().readTree(new File(dir, "docs/launcher-remote-commands.json"))
                .get("commands").get("setSetting").get("allowList");
        int count = 0;
        for (Iterator<String> nss = list.fieldNames(); nss.hasNext(); ) {
            String ns = nss.next();
            for (Iterator<String> keys = list.get(ns).fieldNames(); keys.hasNext(); ) {
                String key = keys.next();
                JsonNode j = list.get(ns).get(key);
                SettingsAllowList.Entry e = SettingsAllowList.entry(ns, key);
                assertTrue(ns + ":" + key + " missing in the class", e != null);
                assertEquals(ns + ":" + key, j.get("level").asText(), e.level);
                assertEquals(ns + ":" + key, j.path("minSdk").asInt(26), e.minSdk);
                count++;
            }
        }
        assertEquals(count, SettingsAllowList.entries().size());
    }
}
