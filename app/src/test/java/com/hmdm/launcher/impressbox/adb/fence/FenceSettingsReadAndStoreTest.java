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
package com.hmdm.launcher.impressbox.adb.fence;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

public class FenceSettingsReadAndStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void readerTakesTheFourSettingsFromTheSource() {
        Map<String, String> m = new HashMap<>();
        m.put("adb_firewall", " ON ");
        m.put("adb_root_route", "su");
        m.put("adb_vpn_net", "10.8.0.77/16");
        m.put("adb_deny_src", "192.0.2.9, 192.0.2.10");
        FenceSettings s = FenceSettings.read(m::get);
        assertEquals(FenceMode.ON, s.mode);
        assertEquals(RootRoute.SU, s.route);
        assertEquals("10.8.0.0/16", s.vpnNet);
        assertEquals(2, s.denySrc.size());
    }

    @Test
    public void nothingSetIsTheCompiledDefault() {
        FenceSettings s = FenceSettings.read(name -> null);
        assertEquals(FenceMode.OFF, s.mode);
        assertEquals(RootRoute.NONE, s.route);
        assertEquals(FenceSettings.DEFAULT_VPN_NET, s.vpnNet);
        assertTrue(s.denySrc.isEmpty());
    }

    @Test
    public void aSourceThatThrowsLeavesTheFenceOff() {
        FenceSettings s = FenceSettings.read(name -> {
            throw new IllegalStateException("settings not ready");
        });
        assertEquals(FenceMode.OFF, s.mode);
        assertEquals(RootRoute.NONE, s.route);
    }

    @Test
    public void garbageValuesFallBackToTheDefaults() {
        Map<String, String> m = new HashMap<>();
        m.put("adb_firewall", "yes please");
        m.put("adb_root_route", "bogus_route");
        m.put("adb_vpn_net", "not a net");
        FenceSettings s = FenceSettings.read(m::get);
        assertEquals(FenceMode.OFF, s.mode);
        // a firewall value that is not off, watch or on is not "off": the machine keeps its state and says so
        assertTrue(s.badSetting);
        assertEquals(RootRoute.NONE, s.route);
        assertEquals(FenceSettings.DEFAULT_VPN_NET, s.vpnNet);
    }

    @Test
    public void missingFileReadsAsNothing() throws IOException {
        FenceStore st = new FenceStore(new File(tmp.getRoot(), "none/fence.txt"));
        assertFalse(st.provisioned());
        FenceMachine.Persisted p = st.load();
        assertEquals(0, p.hardFailureBoots);
        assertFalse(p.rulesApplied);
    }

    @Test
    public void provisionedFlagSticksAndSurvivesNewObjects() {
        File f = new File(tmp.getRoot(), "state/fence.txt");
        FenceStore a = new FenceStore(f);
        assertFalse(a.provisioned());
        a.markProvisioned();
        a.markProvisioned();
        assertTrue(new FenceStore(f).provisioned());
    }

    @Test
    public void persistedStateRoundTripsAndKeepsTheFlag() {
        File f = new File(tmp.getRoot(), "fence.txt");
        FenceStore a = new FenceStore(f);
        a.markProvisioned();
        a.save(new FenceMachine.Persisted(2, 77L, true));
        FenceStore b = new FenceStore(f);
        FenceMachine.Persisted p = b.load();
        assertEquals(2, p.hardFailureBoots);
        assertEquals(77L, p.hardCountedBoot);
        assertTrue(p.rulesApplied);
        assertTrue(b.provisioned());
        // saving the state again does not lose the flag
        b.save(new FenceMachine.Persisted(0, 78L, false));
        assertTrue(new FenceStore(f).provisioned());
        assertFalse(new FenceStore(f).load().rulesApplied);
    }

    @Test
    public void appliedFingerprintBootAndConfigRoundTrip() {
        File f = new File(tmp.getRoot(), "fence.txt");
        FenceStore a = new FenceStore(f);
        String fp = "on|10.67.0.0/24||5555|47155|47156|10123";
        a.save(new FenceMachine.Persisted(1, 5L, true, fp, 42L, "ON|su"));
        FenceMachine.Persisted p = new FenceStore(f).load();
        assertEquals(fp, p.fingerprint);
        assertEquals(42L, p.appliedBoot);
        assertEquals("ON|su", p.config);
        assertEquals(new FenceMachine.Persisted(1, 5L, true, fp, 42L, "ON|su"), p);
        // unknown values read back as unknown, not as empty strings
        a.save(new FenceMachine.Persisted(0, 5L, false));
        p = new FenceStore(f).load();
        assertEquals(null, p.fingerprint);
        assertEquals(Long.MIN_VALUE, p.appliedBoot);
        assertEquals(null, p.config);
    }

    @Test
    public void damagedFileReadsAsNothing() throws IOException {
        File f = tmp.newFile("fence.txt");
        java.nio.file.Files.write(f.toPath(), "provisioned\nrulesApplied=maybe\n\u0000\u0001".getBytes("UTF-8"));
        FenceStore st = new FenceStore(f);
        assertFalse(st.provisioned());
        assertFalse(st.load().rulesApplied);
        assertEquals(0, st.load().hardFailureBoots);
    }
}
