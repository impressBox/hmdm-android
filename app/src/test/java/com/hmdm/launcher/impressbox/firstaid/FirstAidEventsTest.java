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

package com.hmdm.launcher.impressbox.firstaid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.launcher.impressbox.events.EventSpec;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.io.IOException;

/** The two first-aid events must be what the examples of docs/launcher-events.json show: message and payload, key by key. */
public class FirstAidEventsTest {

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

    private static void assertMatchesExample(EventSpec spec) throws IOException {
        JsonNode ex = types.get(spec.type).get("example");
        assertEquals(ex.get("severity").asText(), spec.severity);
        assertEquals(ex.get("message").asText(), spec.message);
        JsonNode expected = MAPPER.readTree(ex.get("action").get("payload").asText());
        assertEquals(spec.type, ex.get("action").get("type").asText());
        ((com.fasterxml.jackson.databind.node.ObjectNode) expected).remove("v"); // put in front by EventDocuments
        // same keys in the same order, same values (the string forms are compared, so the order shows)
        assertEquals(expected.toString(), MAPPER.valueToTree(spec.payload).toString());
    }

    private static FirstAidDecision decision(FirstAidDecision.Kind kind, FirstAidDecision.Reflex reflex,
                                             FirstAidDecision.Action action, FirstAidMode mode, String id, long cond,
                                             int lastHour, Long since, String fg, boolean running) {
        return new FirstAidDecision(kind, reflex, action, mode, id, cond, lastHour, 3, since, fg, running, null);
    }

    @Test
    public void decisionReproducesTheContractExample() throws IOException {
        FirstAidDecision d = decision(FirstAidDecision.Kind.WOULD_ACT, FirstAidDecision.Reflex.PLAYER_GONE,
                FirstAidDecision.Action.START, FirstAidMode.OBSERVE, "fa-0007", 95, 0, null, "com.hmdm.launcher", false);
        assertMatchesExample(FirstAidEvents.decision(d, "com.impressplayer"));
    }

    @Test
    public void resultReproducesTheContractExample() throws IOException {
        FirstAidDecision d = decision(FirstAidDecision.Kind.ACT, FirstAidDecision.Reflex.HEALTH_SILENT,
                FirstAidDecision.Action.RESTART, FirstAidMode.ACT, "fa-0008", 301, 1, 700L, null, false);
        assertMatchesExample(FirstAidEvents.result(d, true, FirstAidEvents.methodOf(d.action, "forceStop"), 21, null));
    }

    @Test
    public void everyDecisionTextOfTheContractIsMadeHere() {
        String enumText = types.get("launcher.firstaid.decision").get("payload").get("decision").asText();
        for (FirstAidDecision.Kind k : FirstAidDecision.Kind.values()) {
            if (k == FirstAidDecision.Kind.NONE) {
                continue;
            }
            for (FirstAidDecision.Action a : FirstAidDecision.Action.values()) {
                FirstAidDecision d = decision(k, FirstAidDecision.Reflex.PLAYER_GONE, a, FirstAidMode.ACT, "x", 1, 0, null,
                        null, false);
                assertTrue(d.decisionWire() + " is in the contract", enumText.contains(d.decisionWire()));
            }
        }
    }

    @Test
    public void everyReflexTextIsInTheContract() {
        String text = types.get("launcher.firstaid.decision").get("payload").get("reflex").asText();
        for (FirstAidDecision.Reflex r : FirstAidDecision.Reflex.values()) {
            assertTrue(r.wire, text.contains(r.wire));
        }
    }

    @Test
    public void aFailedResultCarriesAShortDetailAndIsAnError() {
        FirstAidDecision d = decision(FirstAidDecision.Kind.ACT, FirstAidDecision.Reflex.PLAYER_GONE,
                FirstAidDecision.Action.START, FirstAidMode.ACT, "fa-1", 80, 0, null, null, false);
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 500; i++) {
            longText.append('x');
        }
        EventSpec e = FirstAidEvents.result(d, false, null, 61, longText.toString());
        assertEquals("error", e.severity);
        assertEquals(300, ((String) e.payload.get("detail")).length());
        assertFalse(e.payload.containsKey("method"));
        assertEquals(false, e.payload.get("recovered"));
    }

    @Test
    public void skippedDecisionsSayWhy() {
        FirstAidDecision cap = decision(FirstAidDecision.Kind.SKIPPED_CAP, FirstAidDecision.Reflex.HEALTH_SILENT,
                FirstAidDecision.Action.RESTART, FirstAidMode.ACT, "fa-2", 310, 3, 400L, null, false);
        assertEquals("First aid (act): player health silent for 310 s, not done, 3 per hour already used",
                FirstAidEvents.decision(cap, "p").message);
        FirstAidDecision soon = decision(FirstAidDecision.Kind.SKIPPED_COOLDOWN, FirstAidDecision.Reflex.NOT_IN_FRONT,
                FirstAidDecision.Action.START, FirstAidMode.OBSERVE, "fa-3", 65, 1, 40L, "x.y", false);
        EventSpec e = FirstAidEvents.decision(soon, "p");
        assertEquals("First aid (observe): player not in front for 65 s, not done, too soon after the last one", e.message);
        assertEquals(40L, e.payload.get("sinceLastRestartSec"));
        assertEquals("{behindSec=65, foregroundPackage=x.y, playerRunning=false}", e.payload.get("evidence").toString());
    }

    @Test
    public void recoveredNeedsAHealthyAnswerNotJustAnOkCode() {
        com.fasterxml.jackson.databind.node.ObjectNode healthy = MAPPER.createObjectNode().put("healthy", true);
        com.fasterxml.jackson.databind.node.ObjectNode sick = MAPPER.createObjectNode().put("healthy", false);
        assertTrue(FirstAidEvents.recovered(true, healthy));
        assertFalse(FirstAidEvents.recovered(true, sick));
        assertFalse(FirstAidEvents.recovered(true, MAPPER.createObjectNode()));
        assertFalse(FirstAidEvents.recovered(true, null));
        assertFalse(FirstAidEvents.recovered(false, healthy));
    }

    @Test
    public void aPausedAndANoHealthPortDecisionHaveNoReflexAndSayWhy() {
        FirstAidRules rules = new FirstAidRules(new ActionStore() {
            @Override
            public long[] load() {
                return new long[0];
            }

            @Override
            public void append(long wallMs) {
            }
        });
        FirstAidConfig cfg = new FirstAidConfig(FirstAidMode.OBSERVE, 60_000, 300_000, true, null);
        FirstAidObservation obs = new FirstAidObservation(1_000_000, 1_800_000_000_000L, "com.p",
                FirstAidObservation.Process.PRESENT, false, null, null);
        FirstAidDecision paused = rules.tick(cfg, obs, new FirstAidSnapshot(true, true, false, true, null, true, false));
        EventSpec e = FirstAidEvents.decision(paused, "com.p");
        assertEquals("launcher.firstaid.decision", e.type);
        assertEquals("paused", e.payload.get("decision"));
        assertEquals("adbSession", e.payload.get("reason"));
        assertFalse(e.payload.containsKey("reflex"));
        assertFalse(e.payload.containsKey("action"));
        assertEquals("First aid (observe): paused, adbSession", e.message);

        FirstAidDecision none = rules.tick(cfg, obs, new FirstAidSnapshot(true, false, false, true, null, false, false));
        EventSpec n = FirstAidEvents.decision(none, "com.p");
        assertEquals("noHealthPort", n.payload.get("decision"));
        assertFalse(n.payload.containsKey("reason"));
    }
}
