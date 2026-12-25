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
package com.hmdm.launcher.impressbox.status;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.launcher.impressbox.events.BuiltDocument;
import com.hmdm.launcher.impressbox.events.EventDocuments;
import com.hmdm.launcher.impressbox.events.Sequence;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.TimeZone;

/** launcher.status: the builder must reproduce the contract example byte for byte, and leave unknown values out. */
public class StatusPayloadTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static JsonNode example;

    @BeforeClass
    public static void loadContract() throws IOException {
        File dir = new File("").getAbsoluteFile();
        while (dir != null && !new File(dir, "docs/launcher-events.json").isFile()) {
            dir = dir.getParentFile();
        }
        if (dir == null) {
            throw new AssertionError("docs/launcher-events.json not found");
        }
        example = MAPPER.readTree(new File(dir, "docs/launcher-events.json")).get("types").get("launcher.status").get("example");
    }

    private static EventDocuments documents() {
        final long ts = example.get("ts").asLong();
        EventDocuments d = new EventDocuments(example.get("hmdmNumber").asText(), example.get("serial").asText(),
                example.get("launcherVersion").asText(), new Sequence() {
            @Override
            public long next() {
                return example.get("seq").asLong();
            }
        }, new EventDocuments.Clock() {
            @Override
            public long nowMs() {
                return ts;
            }
        }, TimeZone.getTimeZone("Europe/Vilnius"));
        d.setDeviceId(example.get("deviceId").asText());
        return d;
    }

    private static StatusSnapshot full() {
        StatusSnapshot s = new StatusSnapshot();
        s.uptimeMs = 941250;
        s.bootCount = 212L;
        s.bootEpoch = 1797235158L;
        s.deviceOwner = true;
        s.buildKind = "release";
        s.deviceIdSource = "player";
        s.level = "owner";
        s.permissions = Arrays.asList("READ_LOGS", "DUMP");
        s.vendorAdapters = Collections.emptyList();
        s.homePackage = "com.hmdm.launcher";
        s.foregroundPackage = "com.impressplayer";
        s.kiosk = false;
        s.player = new StatusSnapshot.Player();
        s.player.pkg = "com.impressplayer";
        s.player.installed = true;
        s.player.enabled = true;
        s.player.version = "2.1.21";
        s.player.running = true;
        s.vpn = new java.util.LinkedHashMap<>();
        s.vpn.put("enabled", true);
        s.vpn.put("state", "up");
        s.vpn.put("address", "192.0.2.12");
        s.vpn.put("handshakeAgeSec", 48L);
        s.vpn.put("alwaysOn", true);
        s.adb = new StatusSnapshot.Adb();
        s.adb.adbMode = "on_demand";
        s.adb.adbEnabled = false;
        s.adb.tcpPort = 0;
        s.adb.wirelessDebugging = false;
        s.adb.sessionOpen = false;
        s.storage = new StatusSnapshot.Storage();
        s.storage.freeBytes = 5476083302L;
        s.storage.totalBytes = 12884901888L;
        s.memory = new StatusSnapshot.Memory();
        s.memory.availBytes = 812646400L;
        s.memory.totalBytes = 2064424960L;
        s.memory.low = false;
        s.network = new StatusSnapshot.Network();
        s.network.type = "ethernet";
        s.network.validated = true;
        s.mdm = new StatusSnapshot.Mdm();
        s.mdm.lastSyncAgeSec = 312L;
        s.mdm.failuresInRow = 0;
        s.firstAid = new StatusSnapshot.FirstAid();
        s.firstAid.mode = "observe";
        s.firstAid.restartsLastHour = 0;
        s.queue = new StatusSnapshot.Queue();
        s.queue.pending = 3;
        s.queue.droppedSinceBoot = 0L;
        return s;
    }

    private static BuiltDocument document(EventDocuments d, StatusSnapshot s) {
        return d.event(StatusPayload.TYPE, EventDocuments.SEVERITY_INFO, StatusPayload.message(s), StatusPayload.build(s));
    }

    @Test
    public void fullSnapshotReproducesTheContractExample() throws IOException {
        BuiltDocument built = document(documents(), full());
        JsonNode actual = MAPPER.readTree(built.json);
        assertEquals(example, actual);
        assertEquals(example.get("action").get("payload").asText(), actual.get("action").get("payload").asText());
        assertEquals(example.get("message").asText(), actual.get("message").asText());
    }

    @Test
    public void unknownValuesAreLeftOutNeverNull() {
        StatusSnapshot s = new StatusSnapshot();
        s.uptimeMs = 1000;
        s.deviceOwner = false;
        s.player = new StatusSnapshot.Player();
        s.player.pkg = "com.impressplayer";
        s.vpn = new java.util.LinkedHashMap<>();
        Map<String, Object> p = StatusPayload.build(s);
        assertEquals(Arrays.asList("uptimeMs", "deviceOwner", "player", "vpn"), Arrays.asList(p.keySet().toArray()));
        assertFalse(((Map<?, ?>) p.get("player")).containsKey("version"));
        assertFalse(((Map<?, ?>) p.get("player")).containsKey("running"));
        assertFalse(p.containsValue(null));
    }

    @Test
    public void messageForABoxWithoutPlayerAndVpn() {
        StatusSnapshot s = new StatusSnapshot();
        s.player = new StatusSnapshot.Player();
        s.player.installed = false;
        s.vpn = new java.util.LinkedHashMap<>();
        s.vpn.put("enabled", false);
        s.adb = new StatusSnapshot.Adb();
        s.adb.adbEnabled = true;
        s.adb.tcpPort = 5555;
        String m = StatusPayload.message(s);
        assertTrue(m, m.startsWith("Status: player not installed, VPN off, ADB on tcp 5555"));
    }

    @Test
    public void messageWhenNothingIsKnown() {
        assertEquals("Status: player unknown, VPN unknown, ADB unknown", StatusPayload.message(new StatusSnapshot()));
    }

    @Test
    public void deviceIdIsInTheDocumentOnlyWhenKnown() throws IOException {
        EventDocuments d = documents();
        assertEquals("3f9c1e0b7a6d4c52", MAPPER.readTree(document(d, full()).json).get("deviceId").asText());
        d.setDeviceId(null);
        assertFalse(MAPPER.readTree(document(d, full()).json).has("deviceId"));
    }
}
