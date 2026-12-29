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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/** The P1.3 builders must give what the examples of docs/launcher-events.json show: message, payload keys and order. */
public class StructuredEventsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static JsonNode types;

    @BeforeClass
    public static void loadContract() throws IOException {
        File dir = new File("").getAbsoluteFile();
        while (dir != null && !new File(dir, "docs/launcher-events.json").isFile()) {
            dir = dir.getParentFile();
        }
        if (dir == null) {
            throw new AssertionError("docs/launcher-events.json not found");
        }
        types = MAPPER.readTree(new File(dir, "docs/launcher-events.json")).get("types");
    }

    private static void assertMatchesExample(String type, EventSpec spec) throws IOException {
        JsonNode ex = types.get(type).get("example");
        assertEquals(type, spec.type);
        assertEquals(ex.get("severity").asText(), spec.severity);
        assertEquals(ex.get("message").asText(), spec.message);
        JsonNode expected = MAPPER.readTree(ex.get("action").get("payload").asText());
        JsonNode actual = MAPPER.valueToTree(spec.payload);
        // "v" is put in front by EventDocuments
        List<String> expectedKeys = new ArrayList<>();
        for (Iterator<String> it = expected.fieldNames(); it.hasNext(); ) {
            String k = it.next();
            if (!k.equals("v")) {
                expectedKeys.add(k);
            }
        }
        List<String> actualKeys = new ArrayList<>();
        for (Iterator<String> it = actual.fieldNames(); it.hasNext(); ) {
            actualKeys.add(it.next());
        }
        assertEquals(type + ": keys and order", expectedKeys, actualKeys);
        for (String k : expectedKeys) {
            assertEquals(type + ": " + k, expected.get(k).toString(), actual.get(k).toString());
        }
    }

    @Test
    public void bootMatchesExample() throws IOException {
        assertMatchesExample("launcher.boot", StructuredEvents.boot(212L, "reboot,shell", 41250, 16392, "6.39.2",
                null, "11", 30, "Example", "TV-BOX-1", true, null, null));
    }

    @Test
    public void bootWithoutCountOrReasonLeavesThemOut() {
        EventSpec s = StructuredEvents.boot(null, null, 5000, 16392, "6.39.2", null, "9", 28, "X", "Y", false, null,
                null);
        assertFalse(s.payload.containsKey("bootCount"));
        assertFalse(s.payload.containsKey("bootReason"));
        assertEquals("Boot, launcher 6.39.2", s.message);
        assertEquals(false, s.payload.get("deviceOwner"));
        assertFalse(s.payload.containsValue(null));
    }

    @Test
    public void bootAfterUpdateAndWithEpoch() {
        EventSpec s = StructuredEvents.boot(7L, "", 1000, 2, "6.40", "6.39.2", "11", 30, "X", "Y", true,
                1_797_235_200_000L, 1_797_235_000_000L);
        assertEquals("6.39.2", s.payload.get("previousVersion"));
        assertEquals(1_797_235_200_000L, s.payload.get("bootEpochMs"));
        assertEquals(1_797_235_000_000L, s.payload.get("lastSeenTs"));
        assertFalse("empty reason is left out", s.payload.containsKey("bootReason"));
        assertEquals("Boot 7, launcher 6.40 (was 6.39.2)", s.message);
    }

    @Test
    public void configUpdatedMatchesExample() throws IOException {
        assertMatchesExample("launcher.config.updated", StructuredEvents.configUpdated("push", true, "LAB TV",
                Arrays.asList("timeZone", "applications"), 1, 0, 1840, null));
    }

    @Test
    public void configUpdatedUnchangedAndFirstSync() {
        EventSpec none = StructuredEvents.configUpdated("periodic", false, null, new ArrayList<String>(), null, null,
                120, "abc123abc123");
        assertEquals("Configuration updated (periodic): no change", none.message);
        assertFalse(none.payload.containsKey("changedKeys"));
        assertEquals("abc123abc123", none.payload.get("configRevision"));
        EventSpec first = StructuredEvents.configUpdated("boot", true, null, null, null, null, 5, null);
        assertEquals("Configuration updated (boot): changed", first.message);
        assertFalse(first.payload.containsKey("changedKeys"));
    }

    @Test
    public void changedKeysAreCappedAtFifty() {
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            many.add("k" + i);
        }
        EventSpec s = StructuredEvents.configUpdated("push", true, null, many, null, null, 1, null);
        assertEquals(50, ((List<?>) s.payload.get("changedKeys")).size());
        assertTrue(s.message, s.message.contains("80 settings changed"));
    }

    @Test
    public void safeModeMatchesExample() throws IOException {
        assertMatchesExample("launcher.safemode.state", StructuredEvents.safeMode("safe", 3, 0, 1800L, 16392L));
        EventSpec back = StructuredEvents.safeMode("recovered", 0, 0, null, 16392L);
        assertEquals("info", back.severity);
        assertFalse(back.payload.containsKey("retryInSec"));
    }

    @Test
    public void configFailedMatchesExample() throws IOException {
        assertMatchesExample("launcher.config.failed", StructuredEvents.configFailed("periodic", "connect", null,
                "timeout", 3));
    }

    @Test
    public void appEventsMatchExamples() throws IOException {
        assertMatchesExample("launcher.app.installed", StructuredEvents.appInstalled("com.impressplayer", "2.1.21",
                20121L, "config", null, 48200L));
        assertMatchesExample("launcher.app.updated", StructuredEvents.appUpdated("com.impressplayer", "2.1.21",
                20121L, "2.1.20", "config", null, 51900L));
        assertMatchesExample("launcher.app.removed", StructuredEvents.appRemoved("com.example.oldapp", "1.4", 14L,
                "config", null));
        assertMatchesExample("launcher.app.failed", StructuredEvents.appFailed("com.impressplayer", "update",
                "install", "2.1.21", "2.1.20", "INSTALL_FAILED_INSUFFICIENT_STORAGE", null, 2, "config", null));
    }

    @Test
    public void appEventsWithUnknownVersions() {
        assertEquals("Installed com.x", StructuredEvents.appInstalled("com.x", null, null, "config", null, null).message);
        assertEquals("Updated com.x", StructuredEvents.appUpdated("com.x", null, null, null, "config", null, null).message);
        EventSpec rm = StructuredEvents.appFailed("com.x", "remove", "uninstall", null, "1.0", "still installed", null,
                1, "push", null);
        assertEquals("Removal of com.x failed at uninstall: still installed (attempt 1)", rm.message);
        assertEquals("error", rm.severity);
        EventSpec dl = StructuredEvents.appFailed("com.x", "install", "download", "2.0", null, null, 404, 1, "config",
                "7b1d6f0e");
        assertEquals("Install of com.x to 2.0 failed at download (attempt 1)", dl.message);
        assertEquals(404, dl.payload.get("httpStatus"));
        assertEquals("7b1d6f0e", dl.payload.get("cmdId"));
    }

    @Test
    public void reasonIsOneLineAtMostThreeHundredCharacters() {
        StringBuilder b = new StringBuilder("line one\nline two ");
        for (int i = 0; i < 400; i++) {
            b.append('x');
        }
        String r = StructuredEvents.cutReason(b.toString());
        assertEquals(300, r.length());
        assertFalse(r.contains("\n"));
        assertNull(StructuredEvents.cutReason("  \n "));
        assertNull(StructuredEvents.cutReason(null));
    }

    @Test
    public void pushMatchesExample() throws IOException {
        assertMatchesExample("launcher.push.received", StructuredEvents.pushReceived("configUpdated", 0, "polling",
                true, null));
    }

    @Test
    public void pushCarriesOnlyTypeSizeAndCommandId() {
        EventSpec s = StructuredEvents.pushReceived("impressbox.cmd", 321, null, true,
                "7b1d6f0e-3c1a-4e55-9a51-0c9d2f6f4a10");
        assertEquals(Arrays.asList("messageType", "payloadBytes", "handled", "cmdId"),
                new ArrayList<>(s.payload.keySet()));
        EventSpec odd = StructuredEvents.pushReceived("bad type with spaces {\"x\":1}", 5, null, false, null);
        assertEquals("other", odd.payload.get("messageType"));
        assertEquals("Push received: other", odd.message);
        assertEquals("other", StructuredEvents.pushReceived(null, 0, null, false, null).payload.get("messageType"));
    }

    @Test
    public void everySpecPassesThroughTheDocumentBuilder() {
        EventDocuments docs = new EventDocuments("LAB_X", "SER", "6.39.2", new Sequence() {
            long n;

            @Override
            public long next() {
                return ++n;
            }
        }, new EventDocuments.Clock() {
            @Override
            public long nowMs() {
                return 1_797_235_200_000L;
            }
        }, java.util.TimeZone.getTimeZone("UTC"));
        EventSpec[] specs = {
                StructuredEvents.boot(1L, "cold", 1, 1, "6", null, "9", 28, "a", "b", true, null, null),
                StructuredEvents.configUpdated("push", true, null, Arrays.asList("a"), null, null, 1, "r"),
                StructuredEvents.configFailed("boot", "http", 500, "x", 1),
                StructuredEvents.appInstalled("p", "1", 1L, "config", null, 1L),
                StructuredEvents.pushReceived("reboot", 0, null, true, null)};
        for (EventSpec s : specs) {
            BuiltDocument d = docs.event(s.type, s.severity, s.message, s.payload);
            assertTrue(d.json, d.json.contains("\"type\":\"" + s.type + "\""));
            assertTrue(d.json, d.json.contains("\"payload\":\"{\\\"v\\\":1"));
        }
    }
}
