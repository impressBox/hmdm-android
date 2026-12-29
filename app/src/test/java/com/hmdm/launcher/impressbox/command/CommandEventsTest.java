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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.launcher.impressbox.events.BuiltDocument;
import com.hmdm.launcher.impressbox.events.EventDocuments;
import com.hmdm.launcher.impressbox.events.Sequence;

import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.TimeZone;

public class CommandEventsTest {

    private static final String ID = "7b1d6f0e-3c1a-4e55-9a51-0c9d2f6f4a10";

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode body(String line, String stage) throws Exception {
        assertTrue(line, line.startsWith("IBCMD " + stage + " {"));
        return mapper.readTree(line.substring(("IBCMD " + stage + " ").length()));
    }

    private JsonNode example(String type) throws Exception {
        return TestSupport.eventsContract().get("types").get(type).get("example");
    }

    private BuiltDocument build(JsonNode example, CommandEvent e) {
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
        b.setDeviceId(example.get("deviceId").asText());
        return b.event(e.type, e.severity, e.message, e.payload, ts, false);
    }

    private void assertSameAsExample(String type, CommandEvent e) throws Exception {
        JsonNode ex = example(type);
        BuiltDocument d = build(ex, e);
        JsonNode actual = mapper.readTree(d.json);
        assertEquals(ex, actual);
        assertEquals("payload string byte for byte", ex.get("action").get("payload").asText(),
                actual.get("action").get("payload").asText());
        List<String> want = new ArrayList<>();
        for (Iterator<String> it = ex.fieldNames(); it.hasNext(); ) {
            want.add(it.next());
        }
        List<String> got = new ArrayList<>();
        for (Iterator<String> it = actual.fieldNames(); it.hasNext(); ) {
            got.add(it.next());
        }
        assertEquals(want, got);
    }

    private CommandRequest adbRequest() {
        ObjectNode args = mapper.createObjectNode().put("minutes", 30);
        return new CommandRequest(ID, "adbSession", args, "user:42", CallerType.PUSH);
    }

    @Test
    public void receivedReproducesTheContractExample() throws Exception {
        VerifiedCommand signed = new VerifiedCommand("lab-1", ID, "LAB_EXAMPLE0001", "adbSession",
                mapper.createObjectNode().put("minutes", 30), 1797235218L, 1797235818L, "user:42");
        assertSameAsExample("launcher.cmd.received", CommandEvents.received(adbRequest(), signed));
    }

    @Test
    public void startedReproducesTheContractExample() throws Exception {
        assertSameAsExample("launcher.cmd.started", CommandEvents.started(adbRequest()));
    }

    @Test
    public void resultReproducesTheContractExample() throws Exception {
        ObjectNode d = mapper.createObjectNode();
        d.put("adbEnabled", true);
        d.put("tcpPort", 5555);
        d.put("wirelessDebugging", false);
        d.put("expiresAt", 1797237020L);
        d.put("adbMode", "on_demand");
        assertSameAsExample("launcher.cmd.result", CommandEvents.result(adbRequest(),
                new CommandResult(CommandCode.OK, "ADB open for 30 minutes", d), 640));
    }

    @Test
    public void rejectedHasTheContractFieldsAndNoPayloadText() throws Exception {
        JsonNode ex = example("launcher.cmd.rejected");
        String envelope = "ibc1.lab-1." + new String(new char[401]).replace('\0', 'Q');
        envelope = envelope.substring(0, 412);
        CommandEvent e = CommandEvents.rejected(envelope, CommandEvents.kidOf(envelope), 2, 0);
        assertEquals(ex.get("message").asText(), e.message);
        assertEquals("launcher.cmd.rejected", e.type);
        assertEquals("warn", e.severity);
        assertEquals("[code, codeName, keyId, envelopeBytes, envelopeSha256]", e.payload.keySet().toString());
        assertEquals(11, e.payload.get("code"));
        assertEquals("BAD_SIGNATURE", e.payload.get("codeName"));
        assertEquals("lab-1", e.payload.get("keyId"));
        assertEquals(412, e.payload.get("envelopeBytes"));
        assertEquals(64, ((String) e.payload.get("envelopeSha256")).length());
        assertFalse(e.payload.toString().contains("QQQQ"));
        assertFalse(e.line.contains("QQQQ"));
        // the example's payload has the same keys in the same order
        assertEquals("{\"v\":1,\"code\":11,\"codeName\":\"BAD_SIGNATURE\",\"keyId\":\"lab-1\",\"envelopeBytes\":412,"
                + "\"envelopeSha256\":\"9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08\"}",
                ex.get("action").get("payload").asText());
    }

    @Test
    public void rejectedSaysHowManyWereHeldBack() {
        CommandEvent e = CommandEvents.rejected("ibc1.lab-1.x.y", "lab-1", 1, 7);
        assertEquals(7, e.payload.get("suppressed"));
        assertFalse(CommandEvents.rejected("ibc1.lab-1.x.y", "lab-1", 1, 0).payload.containsKey("suppressed"));
    }

    @Test
    public void rejectedWithoutAReadableKeyHasNoKeyId() {
        CommandEvent e = CommandEvents.rejected("garbage", CommandEvents.kidOf("garbage"), 1, 0);
        assertFalse(e.payload.containsKey("keyId"));
        assertEquals(7, e.payload.get("envelopeBytes"));
    }

    @Test
    public void refusedReceivedCarriesCodeNameAndReasonAndIsLogged() throws Exception {
        VerifyResult v = VerifyResult.refuse(CommandCode.EXPIRED, 5, "the command expired").about(ID, "reboot", "user:1");
        CommandEvent e = CommandEvents.receivedRefused(v, "lab-1");
        assertEquals("launcher.cmd.received", e.type);
        assertEquals("warn", e.severity);
        assertEquals(ID, e.payload.get("cmdId"));
        assertEquals("user:1", e.payload.get("actor"));
        assertEquals(9, e.payload.get("code"));
        assertEquals("EXPIRED", e.payload.get("codeName"));
        assertEquals("the command expired", e.payload.get("reason"));
        assertTrue(e.logLine);
        assertEquals("EXPIRED", body(e.line, "received").get("codeName").asText());
    }

    @Test
    public void refusedReceivedBeforeTheIdentityIsTrustedHasNoCmdId() {
        VerifyResult v = VerifyResult.refuse(CommandCode.BAD_ARGUMENT, 3, "not a command");
        CommandEvent e = CommandEvents.receivedRefused(v, "lab-1");
        assertFalse(e.payload.containsKey("cmdId"));
        assertFalse(e.payload.containsKey("cmd"));
        assertFalse(e.payload.containsKey("actor"));
    }

    @Test
    public void aHostileKeyIdIsNotCopiedIntoTheLog() {
        assertEquals("?", CommandEvents.kidOf("ibc1.A B\nC.x.y"));
        assertEquals("?", CommandEvents.kidOf("garbage"));
        assertEquals("?", CommandEvents.kidOf(null));
        assertEquals("?", CommandEvents.kidOf("ibc1." + new String(new char[40]).replace('\0', 'a') + ".x.y"));
    }

    @Test
    public void resultLineHoldsCodeNameMessageAndData() throws Exception {
        ObjectNode d = mapper.createObjectNode();
        d.put("bootCount", 7);
        CommandRequest r = new CommandRequest("id-1", "reboot", mapper.createObjectNode(), "user:1", CallerType.PUSH);
        CommandEvent e = CommandEvents.result(r, new CommandResult(CommandCode.RATE_LIMITED, "slow down", d), 5);
        JsonNode n = body(e.line, "result");
        assertEquals(13, n.get("code").asInt());
        assertEquals("RATE_LIMITED", n.get("codeName").asText());
        assertEquals("slow down", n.get("message").asText());
        assertEquals(7, n.get("data").get("bootCount").asInt());
        assertEquals("push", n.get("caller").asText());
        assertEquals("id-1", n.get("id").asText());
        assertEquals("warn", e.severity);
        assertEquals(EventSink.WARN, e.level);
    }

    @Test
    public void severityOfAResultFollowsTheCode() {
        CommandRequest r = adbRequest();
        assertEquals("info", CommandEvents.result(r, CommandResult.ok("x"), 0).severity);
        assertEquals("error", CommandEvents.result(r, CommandResult.of(CommandCode.FAILED, "x"), 0).severity);
        assertEquals("error", CommandEvents.result(r, CommandResult.of(CommandCode.ROLLED_BACK, "x"), 0).severity);
        assertEquals("warn", CommandEvents.result(r, CommandResult.of(CommandCode.RATE_LIMITED, "x"), 0).severity);
        assertEquals("warn", CommandEvents.result(r, CommandResult.of(CommandCode.NEEDS_PRIVILEGE, "x"), 0).severity);
    }

    @Test
    public void resultDataIsAbsentWhenEmpty() {
        assertFalse(CommandEvents.result(adbRequest(), CommandResult.ok("x"), 0).payload.containsKey("data"));
    }

    @Test
    public void secretLookingKeysAreHiddenEverywhere() throws Exception {
        ObjectNode d = mapper.createObjectNode();
        d.putObject("net").put("Passphrase", "x").put("ssid", "ok");
        d.putArray("list").addObject().put("apiToken", "t");
        CommandEvent e = CommandEvents.result(adbRequest(), new CommandResult(CommandCode.OK, "m", d), 0);
        assertFalse(e.line.contains("\"x\""));
        assertFalse(e.line.contains("\"t\""));
        assertTrue(e.line.contains("\"ssid\":\"ok\""));
        // and the document builder masks them again
        String doc = build(example("launcher.cmd.result"), e).json;
        assertFalse(doc, doc.contains("\\\"x\\\""));
        assertTrue(doc, doc.contains("\\\"Passphrase\\\":\\\"***\\\""));
    }

    @Test
    public void aSecretArgumentIsMaskedInTheReceivedDocumentAndTheStartedLine() throws Exception {
        ObjectNode args = mapper.createObjectNode().put("ssid", "lab").put("passphrase", "hunter2");
        CommandRequest r = new CommandRequest(ID, "wifiAdd", args, "user:1", CallerType.PUSH);
        VerifiedCommand signed = new VerifiedCommand("lab-1", ID, "D", "wifiAdd", args, 1, 2, "user:1");
        CommandEvent received = CommandEvents.received(r, signed);
        CommandEvent started = CommandEvents.started(r);
        assertFalse(received.payload.toString().contains("hunter2"));
        assertFalse(started.line.contains("hunter2"));
        assertEquals("hunter2", args.get("passphrase").asText()); // the input is not changed
        String doc = build(example("launcher.cmd.received"), received).json;
        assertFalse(doc, doc.contains("hunter2"));
        assertTrue(doc, doc.contains("\\\"passphrase\\\":\\\"***\\\""));
        assertTrue(doc, doc.contains("\\\"ssid\\\":\\\"lab\\\""));
    }

    @Test
    public void messagesWithNewlinesStayOneLine() {
        CommandEvent e = CommandEvents.result(adbRequest(), new CommandResult(CommandCode.FAILED, "a\nb\r\nc", null), 0);
        assertFalse(e.line.contains("\n"));
        assertFalse(e.line.contains("\r"));
    }

    @Test
    public void onlyResultAndRefusalLinesCarryADocumentOfTheirOwn() {
        assertTrue(CommandEvents.isDocumentedLine("IBCMD result {\"id\":1}"));
        assertTrue(CommandEvents.isDocumentedLine("IBCMD received {\"id\":1}"));
        assertFalse(CommandEvents.isDocumentedLine("IBCMD started {}"));
        assertFalse(CommandEvents.isDocumentedLine("IBCMD reboot by user:1 reason="));
        assertFalse(CommandEvents.isDocumentedLine("something else"));
        assertFalse(CommandEvents.isDocumentedLine(null));
    }

    @Test
    public void everyLineOfAnEventIsOneOfTheDocumentedOnesWhenItIsLogged() {
        CommandRequest r = adbRequest();
        assertTrue(CommandEvents.isDocumentedLine(CommandEvents.result(r, CommandResult.ok("x"), 0).line));
        assertTrue(CommandEvents.isDocumentedLine(CommandEvents.rejected("e", "k", 1, 0).line));
        assertTrue(CommandEvents.isDocumentedLine(CommandEvents.receivedRefused(
                VerifyResult.refuse(CommandCode.EXPIRED, 5, "x"), "k").line));
        assertFalse(CommandEvents.started(r).logLine);
    }
}
