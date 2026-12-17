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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** The report map must carry the fields the contract documents, in its order. */
public class FenceReportTest {

    private static JsonNode contractType() throws IOException {
        File dir = new File("").getAbsoluteFile();
        while (dir != null && !new File(dir, "docs/launcher-events.json").isFile()) {
            dir = dir.getParentFile();
        }
        if (dir == null) {
            throw new AssertionError("docs/launcher-events.json not found");
        }
        return new ObjectMapper().readTree(new File(dir, "docs/launcher-events.json")).get("types")
                .get(FenceReport.EVENT_TYPE);
    }

    private static List<String> names(JsonNode node) {
        List<String> l = new ArrayList<>();
        for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            l.add(it.next());
        }
        return l;
    }

    @Test
    public void exampleOfTheContractIsWhatTheReportGives() throws IOException {
        FenceSettings s = FenceSettings.parse("on", "su", null, null);
        FenceMachine m = new FenceMachine();
        m.tick(new FenceMachine.Inputs(s, true, null, 1, 41_250, false), 0);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 0);
        Map<String, Object> map = FenceReport.toMap(m, s, Canaries.allRefused());
        JsonNode type = contractType();
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode example = (ObjectNode) mapper.readTree(type.get("example").get("action").get("payload").asText());
        example.remove("v");
        JsonNode actual = mapper.valueToTree(map);
        // as text: a long and an int node of the same number are not equal as nodes
        assertEquals(example.toString(), actual.toString());
        assertEquals(names(example), names(actual));
    }

    @Test
    public void everyReportedFieldIsDocumented() throws IOException {
        List<String> documented = names(contractType().get("payload"));
        FenceSettings s = FenceSettings.parse("on", "su", null, null);
        FenceMachine m = new FenceMachine();
        m.tick(new FenceMachine.Inputs(s, true, null, 1, 5, false), 0);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("lock_busy"), 0);
        for (String k : FenceReport.toMap(m, s, Canaries.allRefused()).keySet()) {
            assertEquals(k, true, documented.contains(k));
        }
        assertEquals("failed", FenceReport.toMap(m, s, null).get("state"));
        assertEquals("soft", FenceReport.toMap(m, s, null).get("failure"));
        assertFalse(FenceReport.toMap(m, s, null).containsKey("canaries"));
        assertFalse(FenceReport.toMap(m, s, null).containsKey("appliedAfterMs"));
    }
}
