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
package com.hmdm.launcher.impressbox.identity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** P5.2: what the player reports is checked, kept on disk and preferred over the computed value. */
public class DeviceIdResolverTest {

    private static final String PLAYER_ID = "VBW2M64I5XQ8N4";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void onlyTheExactPlayerFormatIsAccepted() {
        assertTrue(PlayerDeviceId.validReported("VBW2M64I5XQ8N4"));
        assertTrue(PlayerDeviceId.validReported("11111111111111"));
        assertTrue(PlayerDeviceId.validReported("ZZZZZZZZZZZZZZ"));
        assertFalse(PlayerDeviceId.validReported(null));
        assertFalse(PlayerDeviceId.validReported(""));
        assertFalse(PlayerDeviceId.validReported("VBW2M64I5XQ8N"));      // 13
        assertFalse(PlayerDeviceId.validReported("VBW2M64I5XQ8N45"));    // 15
        assertFalse(PlayerDeviceId.validReported("vbw2m64i5xq8n4"));     // lower case
        assertFalse(PlayerDeviceId.validReported(" VBW2M64I5XQ8N4"));    // nothing is trimmed
        assertFalse(PlayerDeviceId.validReported("VBW2M64I5XQ8N\n"));
        assertFalse(PlayerDeviceId.validReported("VBW2M64I5XQ-N4"));
        assertFalse(PlayerDeviceId.validReported("U-1234567890"));      // the player's error fallback
        assertFalse(PlayerDeviceId.validReported("VBW2M64I5XQ8NÄ"));
    }

    @Test
    public void everyVectorOfThePlayerIsValid() {
        for (String id : new String[] {"VBW2M64I5XQ8N4", "FZJB7WWNTA1VXM", "8AZJQCTIOAE9YO", "MURH67GT97OQ3A",
                "TGBYSPJFWAEXIZ", "5N590PMW23KMHH"}) {
            assertTrue(id, PlayerDeviceId.validReported(id));
        }
    }

    @Test
    public void thePlayersValueBeatsEveryComputedOne() {
        PlayerDeviceId.Seed mac = PlayerDeviceId.seed("aa:bb:cc:dd:ee:ff", "S1", "A1");
        DeviceIdResolver.Choice c = DeviceIdResolver.choose("FZJB7WWNTA1VXM", mac);
        assertEquals("FZJB7WWNTA1VXM", c.deviceId);
        assertEquals("player", c.source);
        assertEquals("player", DeviceIdResolver.choose("FZJB7WWNTA1VXM", null).source);
    }

    @Test
    public void withoutAValidPlayerValueTheComputedOneAndItsSource() {
        PlayerDeviceId.Seed mac = PlayerDeviceId.seed("aa:bb:cc:dd:ee:ff", "S1", "A1");
        DeviceIdResolver.Choice c = DeviceIdResolver.choose(null, mac);
        assertEquals(PLAYER_ID, c.deviceId);
        assertEquals("computed-mac", c.source);
        assertEquals("computed-serial", DeviceIdResolver.choose(null, PlayerDeviceId.seed(null, "abc123xyz", "A1")).source);
        assertEquals("computed-androidid",
                DeviceIdResolver.choose("", PlayerDeviceId.seed(null, null, "9774d56d682e549c")).source);
        assertEquals("TGBYSPJFWAEXIZ",
                DeviceIdResolver.choose("bad", PlayerDeviceId.seed(null, null, "9774d56d682e549c")).deviceId);
    }

    @Test
    public void nothingAtAllGivesNull() {
        assertNull(DeviceIdResolver.choose(null, null));
        assertNull(DeviceIdResolver.choose("not valid", null));
    }

    @Test
    public void storeKeepsTheValueAcrossInstances() throws Exception {
        File file = new File(tmp.getRoot(), "impressbox/identity/player-device-id");
        assertNull(new ReportedDeviceIdStore(file).read());
        assertTrue(new ReportedDeviceIdStore(file).write("FZJB7WWNTA1VXM", 1797235211050L));
        // "restart": a new object over the same file
        assertEquals("FZJB7WWNTA1VXM", new ReportedDeviceIdStore(file).read());
        // a changed id replaces the old one
        assertTrue(new ReportedDeviceIdStore(file).write("8AZJQCTIOAE9YO", 1797235299000L));
        assertEquals("8AZJQCTIOAE9YO", new ReportedDeviceIdStore(file).read());
        assertFalse(new File(file.getParentFile(), "player-device-id.tmp").exists());
    }

    @Test
    public void storeRefusesAnInvalidValueAndKeepsTheOldOne() {
        File file = new File(tmp.getRoot(), "id");
        ReportedDeviceIdStore store = new ReportedDeviceIdStore(file);
        assertTrue(store.write("FZJB7WWNTA1VXM", 1L));
        assertFalse(store.write("short", 2L));
        assertFalse(store.write(null, 2L));
        assertEquals("FZJB7WWNTA1VXM", store.read());
    }

    @Test
    public void writingTheSameValueAgainLeavesTheFileAlone() throws Exception {
        File file = new File(tmp.getRoot(), "id");
        ReportedDeviceIdStore store = new ReportedDeviceIdStore(file);
        assertTrue(store.write("FZJB7WWNTA1VXM", 1L));
        String before = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        assertTrue(store.write("FZJB7WWNTA1VXM", 999L));
        assertEquals(before, new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void aDamagedFileReadsAsNothingReported() throws Exception {
        File file = tmp.newFile("id");
        Files.write(file.toPath(), "garbage\n123\n".getBytes(StandardCharsets.UTF_8));
        assertNull(new ReportedDeviceIdStore(file).read());
        Files.write(file.toPath(), new byte[0]);
        assertNull(new ReportedDeviceIdStore(file).read());
        // and a good value can be written over it
        assertTrue(new ReportedDeviceIdStore(file).write("FZJB7WWNTA1VXM", 1L));
        assertEquals("FZJB7WWNTA1VXM", new ReportedDeviceIdStore(file).read());
    }

    @Test
    public void cachedValueWinsAfterARestartOverTheComputedOne() {
        // The chain the provider runs: store -> resolver
        File file = new File(tmp.getRoot(), "id");
        PlayerDeviceId.Seed androidId = PlayerDeviceId.seed(null, null, "9774d56d682e549c");
        assertEquals("computed-androidid", DeviceIdResolver.choose(new ReportedDeviceIdStore(file).read(), androidId).source);
        new ReportedDeviceIdStore(file).write("FZJB7WWNTA1VXM", 1L);
        DeviceIdResolver.Choice after = DeviceIdResolver.choose(new ReportedDeviceIdStore(file).read(), androidId);
        assertEquals("FZJB7WWNTA1VXM", after.deviceId);
        assertEquals("player", after.source);
    }
}
