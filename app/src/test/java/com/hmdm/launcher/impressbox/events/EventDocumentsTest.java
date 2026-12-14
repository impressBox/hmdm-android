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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * The document builder must reproduce docs/launcher-events.json: every example of every type, byte for byte in
 * the payload string and field for field in the document, and the limits of the contract.
 */
public class EventDocumentsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static JsonNode contract;

    @BeforeClass
    public static void loadContract() throws IOException {
        File dir = new File("").getAbsoluteFile();
        while (dir != null && !new File(dir, "docs/launcher-events.json").isFile()) {
            dir = dir.getParentFile();
        }
        if (dir == null) {
            throw new AssertionError("docs/launcher-events.json not found above " + new File("").getAbsolutePath());
        }
        contract = MAPPER.readTree(new File(dir, "docs/launcher-events.json"));
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private static EventDocuments builderFor(JsonNode example) {
        final long seq = example.get("seq").asLong();
        final long ts = example.get("ts").asLong();
        EventDocuments b = new EventDocuments(example.get("hmdmNumber").asText(), example.get("serial").asText(),
                example.get("launcherVersion").asText(), new Sequence() {
            @Override
            public long next() {
                return seq;
            }
        }, new EventDocuments.Clock() {
            @Override
            public long nowMs() {
                return ts;
            }
        }, TimeZone.getTimeZone("Europe/Vilnius"));
        if (example.has("deviceId")) {
            b.setDeviceId(example.get("deviceId").asText());
        }
        return b;
    }

    private static Map<String, Object> payloadOf(JsonNode example) throws IOException {
        return MAPPER.readValue(example.get("action").get("payload").asText(),
                new TypeReference<LinkedHashMap<String, Object>>() {
                });
    }

    private static EventDocuments plainBuilder(final long[] clock) {
        return new EventDocuments("LAB_X", "SER", "6.39.2", new Sequence() {
            long n;

            @Override
            public long next() {
                return ++n;
            }
        }, new EventDocuments.Clock() {
            @Override
            public long nowMs() {
                return clock[0];
            }
        }, TimeZone.getTimeZone("UTC"));
    }

    private static void assertSameDocument(String where, JsonNode expected, BuiltDocument built) throws IOException {
        JsonNode actual = MAPPER.readTree(built.json);
        assertEquals(where + ": document", expected, actual);
        // same field order as the contract
        List<String> e = new ArrayList<>();
        for (Iterator<String> it = expected.fieldNames(); it.hasNext(); ) {
            e.add(it.next());
        }
        List<String> a = new ArrayList<>();
        for (Iterator<String> it = actual.fieldNames(); it.hasNext(); ) {
            a.add(it.next());
        }
        assertEquals(where + ": field order", e, a);
        if (expected.has("action")) {
            assertTrue(where + ": payload is a string", actual.get("action").get("payload").isTextual());
            assertEquals(where + ": payload text", expected.get("action").get("payload").asText(),
                    actual.get("action").get("payload").asText());
        }
        assertEquals(where + ": ts", expected.get("ts").asLong(), built.ts);
        assertEquals(where + ": seq", expected.get("seq").asLong(), built.seq);
        assertFalse(where + ": no line end", built.json.contains("\n"));
    }

    // ---- contract examples -------------------------------------------------------------------------------------

    @Test
    public void everyTypeExampleIsReproduced() throws IOException {
        JsonNode types = contract.get("types");
        assertEquals(27, types.size());
        int checked = 0;
        for (Iterator<String> it = types.fieldNames(); it.hasNext(); ) {
            String type = it.next();
            JsonNode ex = types.get(type).get("example");
            assertEquals(type, ex.get("action").get("type").asText());
            EventDocuments b = builderFor(ex);
            BuiltDocument built = b.event(type, ex.get("severity").asText(), ex.get("message").asText(),
                    payloadOf(ex), ex.get("ts").asLong(), ex.has("tsEstimated") && ex.get("tsEstimated").asBoolean());
            assertSameDocument(type, ex, built);
            checked++;
        }
        assertEquals(27, checked);
    }

    @Test
    public void plainLineExamplesAreReproduced() throws IOException {
        JsonNode plain = contract.get("plainLogLines");
        for (String name : new String[]{"example", "exampleBeforeDeviceIdIsKnown"}) {
            JsonNode ex = plain.get(name);
            BuiltDocument built = builderFor(ex).plain(ex.get("severity").asText(), ex.get("message").asText(),
                    ex.get("ts").asLong(), false);
            assertSameDocument(name, ex, built);
            assertFalse(name, MAPPER.readTree(built.json).has("action"));
        }
    }

    @Test
    public void chunkExampleIsReproducedByChunkDocument() throws IOException {
        JsonNode ex = contract.get("types").get("launcher.diag.chunk").get("example");
        Map<String, Object> p = payloadOf(ex);
        BuiltDocument built = builderFor(ex).chunkDocument((String) p.get("diagId"), (String) p.get("cmd"),
                (String) p.get("actor"), (String) p.get("section"), (Integer) p.get("index"),
                (Integer) p.get("count"), false, (String) p.get("data"));
        assertSameDocument("chunkDocument", ex, built);
    }

    @Test
    public void eventsDroppedExampleIsReproduced() throws IOException {
        JsonNode ex = contract.get("types").get("launcher.events.dropped").get("example");
        Map<String, Object> p = payloadOf(ex);
        BuiltDocument built = builderFor(ex).eventsDropped(((Number) p.get("dropped")).longValue(),
                ((Number) p.get("fromTs")).longValue(), ((Number) p.get("toTs")).longValue(),
                (String) p.get("reason"));
        assertSameDocument("eventsDropped", ex, built);
    }

    @Test
    public void limitsMatchTheContract() {
        JsonNode l = contract.get("limits");
        assertEquals(l.get("maxMessageChars").asInt(), EventDocuments.MAX_MESSAGE_CHARS);
        assertEquals(l.get("maxPayloadBytes").asInt(), EventDocuments.MAX_PAYLOAD_BYTES);
        assertEquals(l.get("maxDiagPayloadBytes").asInt(), EventDocuments.MAX_DIAG_PAYLOAD_BYTES);
        assertEquals(l.get("maxDiagDataBytes").asInt(), EventDocuments.MAX_DIAG_DATA_BYTES);
        assertEquals(l.get("maxDocumentBytes").asInt(), EventDocuments.MAX_DOCUMENT_BYTES);
        assertEquals(l.get("maxBatchDocuments").asInt(), EventQueue.MAX_BATCH_DOCUMENTS);
        assertEquals(l.get("maxBatchBytes").asLong(), EventQueue.MAX_BATCH_BYTES);
        assertEquals(l.get("queueMaxDocuments").asInt(), EventQueue.DEFAULT_MAX_RECORDS);
        assertEquals(l.get("queueMaxBytes").asLong(), EventQueue.DEFAULT_MAX_BYTES);
        assertEquals(contract.get("contractVersion").asInt(), EventDocuments.CONTRACT_VERSION);
    }

    // ---- fields ------------------------------------------------------------------------------------------------

    @Test
    public void deviceIdIsLeftOutUntilKnownAndUserIsNeverSent() throws IOException {
        long[] clock = {1797235211050L};
        EventDocuments b = plainBuilder(clock);
        JsonNode first = MAPPER.readTree(b.plain("info", "hello").json);
        assertFalse(first.has("deviceId"));
        assertFalse(first.has("user"));
        assertFalse(first.has("tsEstimated"));
        assertEquals("hmdm-launcher", first.get("source").asText());
        assertEquals("launcher", first.get("label").asText());
        b.setDeviceId("abc123");
        assertEquals("abc123", MAPPER.readTree(b.plain("info", "again").json).get("deviceId").asText());
        b.setDeviceId(null);
        assertFalse(MAPPER.readTree(b.plain("info", "cleared").json).has("deviceId"));
        assertEquals(1L, first.get("seq").asLong());
    }

    @Test
    public void estimatedTimeIsMarked() throws IOException {
        JsonNode d = MAPPER.readTree(plainBuilder(new long[]{5}).plain("warn", "x", 1797235211050L, true).json);
        assertTrue(d.get("tsEstimated").asBoolean());
        assertEquals("warn", d.get("severity").asText());
    }

    @Test
    public void emptySerialBecomesUnknown() throws IOException {
        EventDocuments b = new EventDocuments("N", "", "1", new Sequence() {
            @Override
            public long next() {
                return 1;
            }
        }, new EventDocuments.Clock() {
            @Override
            public long nowMs() {
                return 0;
            }
        }, TimeZone.getTimeZone("UTC"));
        assertEquals("unknown", MAPPER.readTree(b.plain("info", "m").json).get("serial").asText());
    }

    @Test
    public void longMessageIsCutAtTheLimitAndNeverBreaksASurrogatePair() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            sb.append("😀"); // 2 chars each
        }
        String msg = MAPPER.readTree(plainBuilder(new long[]{1}).plain("info", sb.toString()).json)
                .get("message").asText();
        assertTrue(msg.length() <= EventDocuments.MAX_MESSAGE_CHARS);
        assertTrue(msg.endsWith("…"));
        assertFalse(Character.isHighSurrogate(msg.charAt(msg.length() - 2)));
    }

    @Test
    public void messageIsOneLineAndSecretsAreMasked() throws IOException {
        String msg = MAPPER.readTree(plainBuilder(new long[]{1}).plain("info",
                "line one\nline two password=hunter2 url https://u:pw@host/x Bearer abcdefghij").json)
                .get("message").asText();
        assertFalse(msg.contains("\n"));
        assertFalse(msg.contains("hunter2"));
        assertFalse(msg.contains(":pw@"));
        assertFalse(msg.contains("abcdefghij"));
        assertTrue(msg.contains("password=***"));
        assertTrue(msg.contains("https://u:***@host/x"));
    }

    @Test
    public void payloadStringsAreRedactedAsText() throws IOException {
        Map<String, Object> inner = new java.util.LinkedHashMap<>();
        inner.put("error", "refused https://u:pw@host/x?api_key=abc123 Authorization: Token t0k3n");
        Map<String, Object> p = new java.util.LinkedHashMap<>();
        p.put("reason", "password=hunter2 failed");
        p.put("pacUrl", "http://user:p@ss@proxy/pac");
        p.put("inner", inner);
        p.put("list", java.util.Arrays.asList("token=zzz", "fine"));
        p.put("key", "adb_mode");
        JsonNode d = MAPPER.readTree(plainBuilder(new long[]{1}).event("launcher.cmd.received", "info", "m", p).json);
        String json = d.get("action").get("payload").asText();
        for (String secret : new String[]{"hunter2", "pw@", "p@ss", "abc123", "t0k3n", "zzz"}) {
            assertFalse(secret + " in " + json, json.contains(secret));
        }
        JsonNode payload = MAPPER.readTree(json);
        assertEquals("password=*** failed", payload.get("reason").asText());
        assertEquals("fine", payload.get("list").get(1).asText());
        assertEquals("adb_mode", payload.get("key").asText());
    }

    // ---- payload -----------------------------------------------------------------------------------------------

    @Test
    public void payloadGetsVersionFirstAndSecretKeysAreMasked() throws IOException {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("cmd", "setWifi");
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ssid", "office");
        args.put("wifiPassword", "hunter2");
        args.put("authToken", "xyz");
        p.put("args", args);
        p.put("skipped", null);
        JsonNode d = MAPPER.readTree(plainBuilder(new long[]{1}).event("launcher.cmd.received", "info", "m", p).json);
        String payload = d.get("action").get("payload").asText();
        assertTrue(payload, payload.startsWith("{\"v\":1,\"cmd\":\"setWifi\""));
        assertFalse(payload.contains("hunter2"));
        assertFalse(payload.contains("xyz"));
        assertFalse("null is not used", payload.contains("null"));
        JsonNode pj = MAPPER.readTree(payload);
        assertEquals("***", pj.get("args").get("wifiPassword").asText());
        assertEquals("office", pj.get("args").get("ssid").asText());
        // the caller's map is not changed
        assertEquals("hunter2", args.get("wifiPassword"));
    }

    @Test
    public void oversizePayloadIsTrimmedLongestStringFirstAndMarked() throws IOException {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("pkg", "com.example.player");
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 60000; i++) {
            big.append('x');
        }
        p.put("reason", big.toString());
        p.put("stage", "download");
        BuiltDocument b = plainBuilder(new long[]{1}).event("launcher.app.failed", "error", "m", p);
        String payload = MAPPER.readTree(b.json).get("action").get("payload").asText();
        assertTrue(payload.getBytes(StandardCharsets.UTF_8).length <= EventDocuments.MAX_PAYLOAD_BYTES);
        JsonNode pj = MAPPER.readTree(payload);
        assertTrue(pj.get("truncated").asBoolean());
        assertEquals("com.example.player", pj.get("pkg").asText());
        assertEquals("download", pj.get("stage").asText());
        assertTrue(pj.get("reason").asText().endsWith("…"));
        assertTrue(pj.get("reason").asText().length() > 30000);
    }

    @Test
    public void oversizeArraysAreCutFromTheEnd() throws IOException {
        Map<String, Object> p = new LinkedHashMap<>();
        List<Object> keys = new ArrayList<>();
        for (int i = 0; i < 6000; i++) {
            keys.add("k" + i);
        }
        p.put("changedKeys", keys);
        BuiltDocument b = plainBuilder(new long[]{1}).event("launcher.config.updated", "info", "m", p);
        JsonNode pj = MAPPER.readTree(MAPPER.readTree(b.json).get("action").get("payload").asText());
        assertTrue(pj.get("truncated").asBoolean());
        JsonNode arr = pj.get("changedKeys");
        assertTrue(arr.size() > 1000 && arr.size() < 6000);
        assertEquals("k0", arr.get(0).asText());
        assertEquals("k" + (arr.size() - 1), arr.get(arr.size() - 1).asText());
    }

    @Test
    public void escapingIsValidJsonForAwkwardText() throws IOException {
        String awkward = "quote\" back\\ nl\n cr\r tab\t bell\u0007 nul\u0000 ls  emoji😀 "
                + "lone\uD800 end ášž";
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("data", awkward);
        BuiltDocument b = plainBuilder(new long[]{1}).event("launcher.diag.chunk", "info", awkward, p);
        assertFalse(b.json.contains("\n"));
        assertFalse(b.json.contains("\r"));
        JsonNode d = MAPPER.readTree(b.json);
        JsonNode pj = MAPPER.readTree(d.get("action").get("payload").asText());
        assertEquals(awkward, pj.get("data").asText());
        // the document is valid UTF-8 text: encoding then decoding gives the same string (no lone surrogate left)
        String json = b.json;
        assertEquals(json, new String(json.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
    }

    @Test
    public void numbersAndBooleansKeepTheirType() throws IOException {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("i", 7);
        p.put("l", 1797148800000L);
        p.put("d", 1.5);
        p.put("b", true);
        JsonNode pj = MAPPER.readTree(MAPPER.readTree(plainBuilder(new long[]{1}).event("t", "info", "m", p).json)
                .get("action").get("payload").asText());
        assertTrue(pj.get("i").isInt());
        assertEquals(1797148800000L, pj.get("l").asLong());
        assertEquals(1.5, pj.get("d").asDouble(), 0);
        assertTrue(pj.get("b").isBoolean());
        try {
            JsonWriter.write(Double.NaN);
            fail();
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    // ---- chunking ----------------------------------------------------------------------------------------------

    private static List<JsonNode> payloadsOf(List<BuiltDocument> docs) throws IOException {
        List<JsonNode> out = new ArrayList<>();
        for (BuiltDocument d : docs) {
            out.add(MAPPER.readTree(MAPPER.readTree(d.json).get("action").get("payload").asText()));
        }
        return out;
    }

    private static String join(List<JsonNode> chunks) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode c : chunks) {
            sb.append(c.get("data").asText());
        }
        return sb.toString();
    }

    @Test
    public void emptySectionIsOneEmptyChunk() throws IOException {
        List<BuiltDocument> docs = plainBuilder(new long[]{1}).diagChunks("c2f0a9d4-88b1", "collectDiag", "user:42",
                "network", "", false);
        assertEquals(1, docs.size());
        JsonNode p = payloadsOf(docs).get(0);
        assertEquals(0, p.get("index").asInt());
        assertEquals(1, p.get("count").asInt());
        assertEquals("", p.get("data").asText());
        assertEquals(0, p.get("bytes").asInt());
        assertEquals("Diag c2f0a9d4 network 1/1", MAPPER.readTree(docs.get(0).json).get("message").asText());
    }

    @Test
    public void longTextIsSplitAtLineEndsAndJoinsBack() throws IOException {
        StringBuilder text = new StringBuilder();
        int line = 0;
        while (text.length() < 350000) {
            text.append("12-14 10:00:12.102  1200  1200 I Tag: line ").append(line++).append('\n');
        }
        List<BuiltDocument> docs = plainBuilder(new long[]{1}).diagChunks("d1", "collectDiag", "user:1", "logcatAll",
                text.toString(), true);
        List<JsonNode> chunks = payloadsOf(docs);
        assertEquals(4, chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            JsonNode c = chunks.get(i);
            assertEquals(i, c.get("index").asInt());
            assertEquals(4, c.get("count").asInt());
            assertTrue(c.get("sectionTruncated").asBoolean());
            assertTrue(c.get("bytes").asInt() <= EventDocuments.MAX_DIAG_DATA_BYTES);
            assertEquals(c.get("bytes").asInt(), c.get("data").asText().getBytes(StandardCharsets.UTF_8).length);
            assertTrue("chunk ends at a line end", c.get("data").asText().endsWith("\n"));
        }
        assertEquals(text.toString(), join(chunks));
    }

    @Test
    public void longLineAndMultibyteTextAreNeverCutInsideACharacter() throws IOException {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 100000; i++) {
            text.append(i % 3 == 0 ? "😀" : i % 3 == 1 ? "š" : "€"); // 4, 2, 3 bytes, no newline
        }
        List<BuiltDocument> docs = plainBuilder(new long[]{1}).diagChunks("d2", "exec", "u", "output",
                text.toString(), false);
        List<JsonNode> chunks = payloadsOf(docs);
        assertTrue(chunks.size() >= 3);
        for (JsonNode c : chunks) {
            assertTrue(c.get("bytes").asInt() <= EventDocuments.MAX_DIAG_DATA_BYTES);
            assertFalse(c.has("sectionTruncated"));
            String data = c.get("data").asText();
            assertFalse(data.contains("�"));
        }
        assertEquals(text.toString(), join(chunks));
    }

    @Test
    public void escapeHeavyTextIsHalvedUntilThePayloadFits() throws IOException {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 90000; i++) {
            text.append('\u0001'); // 1 byte of data, 6 bytes of JSON; twice escaped inside the payload string
        }
        List<BuiltDocument> docs = plainBuilder(new long[]{1}).diagChunks("d3", "exec", "u", "output",
                text.toString(), false);
        assertTrue(docs.size() > 1);
        List<JsonNode> chunks = payloadsOf(docs);
        for (BuiltDocument d : docs) {
            String payload = MAPPER.readTree(d.json).get("action").get("payload").asText();
            assertTrue(payload.getBytes(StandardCharsets.UTF_8).length <= EventDocuments.MAX_DIAG_PAYLOAD_BYTES);
            assertTrue(d.json.getBytes(StandardCharsets.UTF_8).length <= EventDocuments.MAX_DOCUMENT_BYTES);
        }
        int count = chunks.get(0).get("count").asInt();
        assertEquals(count, chunks.size());
        assertEquals(text.toString(), join(chunks));
    }

    /**
     * Logcat text full of quotes and backslashes: the data is escaped once in the payload and again when the payload
     * string is embedded in the line, so a chunk whose payload fits 180 000 bytes can still make a line over 200 000.
     */
    @Test
    public void quoteAndBackslashHeavyTextKeepsEveryLineUnderTheDocumentLimit() throws IOException {
        StringBuilder text = new StringBuilder();
        for (int line = 0; line < 3000; line++) {
            for (int i = 0; i < 40; i++) {
                text.append(i % 2 == 0 ? '"' : '\\');
            }
            text.append('\n');
        }
        EventDocuments b = plainBuilder(new long[]{1});
        List<BuiltDocument> docs = b.diagChunks("d5", "collectDiag", "u", "logcatAll", text.toString(), false);
        assertTrue(docs.size() > 2);
        long maxLine = 0;
        for (BuiltDocument d : docs) {
            int bytes = d.json.getBytes(StandardCharsets.UTF_8).length;
            maxLine = Math.max(maxLine, bytes);
            assertTrue("line of " + bytes + " bytes", bytes <= EventDocuments.MAX_DOCUMENT_BYTES);
            String payload = MAPPER.readTree(d.json).get("action").get("payload").asText();
            assertTrue(payload.getBytes(StandardCharsets.UTF_8).length <= EventDocuments.MAX_DIAG_PAYLOAD_BYTES);
        }
        assertEquals(text.toString(), join(payloadsOf(docs)));
        // the measuring did not use up sequence numbers: they run 1..n without a gap
        for (int i = 0; i < docs.size(); i++) {
            assertEquals(i + 1, docs.get(i).seq);
        }
    }

    @Test
    public void chunkTextIsRedactedBeforeItIsSplit() throws IOException {
        List<BuiltDocument> docs = plainBuilder(new long[]{1}).diagChunks("d4", "exec", "u", "output",
                "wifi psk=topsecret ok\nAuthorization: Bearer abcdef123456\n", false);
        String data = join(payloadsOf(docs));
        assertFalse(data, data.contains("topsecret"));
        assertFalse(data, data.contains("abcdef123456"));
        assertTrue(data, data.contains("psk=***"));
    }

    @Test
    public void splitHelperRespectsTheByteLimitExactly() {
        List<String> parts = EventDocuments.split("aaaa\nbbbb\ncc", 6);
        assertEquals(java.util.Arrays.asList("aaaa\n", "bbbb\n", "cc"), parts);
        assertEquals(java.util.Arrays.asList("ab", "cd"), EventDocuments.split("abcd", 2));
    }
}
