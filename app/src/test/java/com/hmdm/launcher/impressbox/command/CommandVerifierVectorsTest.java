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
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;

/**
 * Runs every test vector of docs/launcher-remote-commands.json, read from the repository at test time. The test
 * public key of the same file is given to a UNIT_TEST key ring; no other build kind can hold it.
 */
@RunWith(Parameterized.class)
public class CommandVerifierVectorsTest {

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> vectors() throws Exception {
        JsonNode vectors = TestSupport.contract().get("testVectors").get("vectors");
        Collection<Object[]> all = new ArrayList<>();
        for (JsonNode v : vectors) {
            all.add(new Object[]{v.get("name").asText(), v});
        }
        return all;
    }

    private final String name;
    private final JsonNode vector;

    public CommandVerifierVectorsTest(String name, JsonNode vector) {
        this.name = name;
        this.vector = vector;
    }

    @Test
    public void vectorGivesTheExpectedAnswer() throws Exception {
        JsonNode testKey = TestSupport.contract().get("testKey");
        CommandKeyRing ring = CommandKeyRing.forUnitTests(Collections.singletonMap(
                testKey.get("kid").asText(), TestSupport.spki(testKey.get("spkiBase64").asText())));
        JsonNode given = vector.get("given");
        InMemorySeenIdStore store = new InMemorySeenIdStore();
        final long now = given.get("now").asLong();
        for (JsonNode id : given.get("seenIds")) {
            store.add(id.asText(), now, now + 600, now);
        }
        CommandVerifier verifier = new CommandVerifier(ring, () -> now, store);

        VerifyResult r = verifier.verify(vector.get("envelope").asText(), given.get("deviceNumber").asText());

        assertEquals(name + ": " + r, vector.get("expect").asText(), r.accepted() ? "ACCEPT" : r.code.name());
        if (r.accepted()) {
            assertTrue(r.command != null && r.step == 0);
        }
    }

    @Test
    public void contractCodesMatchTheEnum() throws Exception {
        JsonNode codes = TestSupport.contract().get("codes");
        assertEquals(CommandCode.values().length, codes.size());
        for (CommandCode c : CommandCode.values()) {
            assertEquals(c.name(), codes.get(c.name()).asInt(), c.number);
        }
    }
}
