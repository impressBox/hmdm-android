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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Caps;
import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Decision;
import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Route;
import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Source;
import com.hmdm.launcher.impressbox.settings.SettingsAllowList.Verdict;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * What the Wake-on-LAN feature wrote before the allow-list (WakeOnLanKeeper: its own scan of every Settings key that
 * looks like Wake-on-LAN, and the server setting wol_settings) must still be written.
 */
public class WolCompatibilityTest {

    private static final Caps OWNER_WSS = new Caps(30, true, true, true);
    private static final Caps OWNER_ONLY = new Caps(30, true, false, false);
    private static final Caps OLD_OWNER_WRITE_SETTINGS = new Caps(26, true, false, true);

    private static Decision wol(String ns, String key, String value, Caps caps) {
        return SettingsAllowList.decide(Source.WOL, ns, key, value, caps);
    }

    @Test
    public void theDocumentedExampleStillWorks() {
        List<String[]> keys = WolKeys.parseExtraKeys("system:xbh_wol_enable=1;global:wake_on_lan=1");
        assertEquals(2, keys.size());
        for (String[] kv : keys) {
            assertTrue(kv[0] + ":" + kv[1], wol(kv[0], kv[1], kv[2], OWNER_WSS).allowed());
        }
    }

    @Test
    public void everyNameThePatternKnowsIsAllowedInEveryNamespace() {
        String[] names = {"wol", "wol_enable", "xbh_wol_enable", "wolEnable", "xbhWol", "WOL_SWITCH", "wake_on_lan",
                "wakeonlan", "WakeOnLan", "wake-on-lan", "lan_wake", "eth_wake_up", "ethernet_wake", "network_standby",
                "net_standby", "wake_up_by_lan", "magic_packet", "wake_on_wlan", "wake_on_ethernet"};
        for (String ns : new String[] {"global", "secure", "system"}) {
            for (String name : names) {
                assertTrue(ns + ":" + name, wol(ns, name, "1", OWNER_WSS).allowed());
            }
        }
    }

    @Test
    public void valuesThatTheScanAndTheServerUse() {
        // onValue() gives these; wol_settings used 0/1/true/on/enable... as typed
        String[] values = {"1", "0", "true", "TRUE", "True", "false", "on", "ON", "On", "enable", "ENABLE", "enabled",
                "ENABLED", "yes", "off", "disable", "disabled", "2", "magic", "ethernet-only"};
        for (String v : values) {
            assertTrue(v, wol("system", "xbh_wol_enable", v, OWNER_WSS).allowed());
        }
    }

    @Test
    public void everyValueTheKeeperWritesFitsTheRule() {
        // WakeOnLanKeeper.onValue turns an "off" value into one of these
        String[] outputs = {"1", "true", "TRUE", "True", "on", "ON", "On", "enable", "ENABLE", "enabled", "ENABLED",
                "yes"};
        for (String v : outputs) {
            assertTrue(v, wol("global", "wake_on_lan", v, OWNER_ONLY).allowed());
        }
    }

    @Test
    public void routesAreTheOnesTheKeeperAlwaysTried() {
        // global/secure: owner API first, then WRITE_SECURE_SETTINGS
        assertEquals(Arrays.asList(Route.DEVICE_OWNER_API, Route.WRITE_SECURE_SETTINGS),
                wol("global", "wake_on_lan", "1", OWNER_WSS).routes.subList(0, 2));
        assertEquals(Arrays.asList(Route.DEVICE_OWNER_API), wol("secure", "wol", "1", OWNER_ONLY).routes);
        // system: owner API (Android 9+), then WRITE_SETTINGS, then WRITE_SECURE_SETTINGS
        assertEquals(Arrays.asList(Route.DEVICE_OWNER_API, Route.WRITE_SETTINGS, Route.WRITE_SECURE_SETTINGS),
                wol("system", "xbh_wol_enable", "1", OWNER_WSS).routes);
        // Android 8: no setSystemSetting, WRITE_SETTINGS app op still works
        assertEquals(Arrays.asList(Route.WRITE_SETTINGS), wol("system", "xbh_wol_enable", "1", OLD_OWNER_WRITE_SETTINGS).routes);
    }

    @Test
    public void noRouteMeansNeedsPrivilegeNotAnAttempt() {
        Decision d = wol("global", "wake_on_lan", "1", new Caps(30, false, false, false));
        assertEquals(Verdict.NEEDS_PRIVILEGE, d.verdict);
    }

    @Test
    public void whatWasArbitraryBeforeIsRefusedNow() {
        // a key without a Wake-on-LAN name, however it is spelled in wol_settings
        assertEquals(Verdict.NOT_LISTED, wol("global", "wifi_on", "0", OWNER_WSS).verdict);
        assertEquals(Verdict.NOT_LISTED, wol("secure", "default_input_method", "x", OWNER_WSS).verdict);
        assertEquals(Verdict.NOT_LISTED, wol("system", "screen_off_timeout", "1", OWNER_WSS).verdict);
        // a value that is not a plain token
        assertEquals(Verdict.BAD_VALUE, wol("global", "wake_on_lan", "1; rm -rf", OWNER_WSS).verdict);
        assertEquals(Verdict.BAD_VALUE, wol("global", "wake_on_lan", "", OWNER_WSS).verdict);
        StringBuilder long65 = new StringBuilder();
        for (int i = 0; i < 65; i++) {
            long65.append('a');
        }
        assertEquals(Verdict.BAD_VALUE, wol("global", "wake_on_lan", long65.toString(), OWNER_WSS).verdict);
        // not a Settings table
        assertEquals(Verdict.NOT_LISTED, wol("launcher", "wol", "1", OWNER_WSS).verdict);
        assertEquals(Verdict.NOT_LISTED, wol("prop", "persist.sys.wol", "1", OWNER_WSS).verdict);
        // the never list wins over a Wake-on-LAN name
        assertEquals(Verdict.NEVER, wol("global", "adb_wol", "1", OWNER_WSS).verdict);
    }

    @Test
    public void parserStillSkipsMalformedItems() {
        List<String[]> keys = WolKeys.parseExtraKeys(
                "system:xbh_wol_enable=1; global:wake_on_lan = true,secure:x=1\nplain_key=on;bad;other:k=1;=1;k=");
        assertEquals(4, keys.size());
        assertEquals("system", keys.get(3)[0]);
        assertEquals("plain_key", keys.get(3)[1]);
        assertTrue(WolKeys.parseExtraKeys(null).isEmpty());
        assertTrue(WolKeys.parseExtraKeys("  ").isEmpty());
    }
}
