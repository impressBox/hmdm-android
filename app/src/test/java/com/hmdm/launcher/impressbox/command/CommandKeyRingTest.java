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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.hmdm.launcher.BuildConfig;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Base64;
import java.util.Collections;
import java.util.stream.Stream;

/** The test key must be accepted by no production build, and no build file may carry it. */
public class CommandKeyRingTest {

    private static String spki(KeyPair p) {
        return Base64.getEncoder().encodeToString(p.getPublic().getEncoded());
    }

    @Test
    public void releaseBuildLoadsOnlyProdKeys() throws Exception {
        String test = spki(TestSupport.newKeyPair());
        String lab = spki(TestSupport.newKeyPair());
        String prod = spki(TestSupport.newKeyPair());
        String cfg = "test-2026-12=" + test + ",lab-a=" + lab + ",prod-a=" + prod;
        CommandKeyRing release = CommandKeyRing.fromConfig(cfg, BuildKind.RELEASE);
        assertTrue(release.contains("prod-a"));
        assertFalse(release.contains("lab-a"));
        assertFalse(release.contains("test-2026-12"));
        assertEquals(1, release.size());
        CommandKeyRing labRing = CommandKeyRing.fromConfig(cfg, BuildKind.LAB);
        assertTrue(labRing.contains("lab-a"));
        assertFalse(labRing.contains("prod-a"));
        assertFalse(labRing.contains("test-2026-12"));
        assertEquals(1, labRing.size());
    }

    @Test
    public void noConfigurableKindAcceptsATestKey() throws Exception {
        // an unknown build kind gives an empty ring; UNIT_TEST cannot be configured
        assertNull(BuildKind.fromConfig("test"));
        assertNull(BuildKind.fromConfig("debug"));
        assertNull(BuildKind.fromConfig(null));
        assertEquals(BuildKind.RELEASE, BuildKind.fromConfig("release"));
        assertEquals(BuildKind.LAB, BuildKind.fromConfig("lab"));
        assertEquals(0, CommandKeyRing.fromConfig("prod-a=" + spki(TestSupport.newKeyPair()), null).size());
        try {
            CommandKeyRing.fromConfig("", BuildKind.UNIT_TEST);
            fail("UNIT_TEST must not be configurable");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void releaseVerifierRefusesTheContractsTestVectors() throws Exception {
        JsonNode contract = TestSupport.contract();
        JsonNode testKey = contract.get("testKey");
        // even when the build is configured with the test key, a release or lab build drops it
        String cfg = testKey.get("kid").asText() + "=" + testKey.get("spkiBase64").asText();
        JsonNode vector = contract.get("testVectors").get("vectors").get(0);
        assertEquals("ACCEPT", vector.get("expect").asText());
        for (BuildKind kind : new BuildKind[]{BuildKind.RELEASE, BuildKind.LAB}) {
            CommandVerifier v = new CommandVerifier(CommandKeyRing.fromConfig(cfg, kind),
                    () -> vector.get("given").get("now").asLong(), new InMemorySeenIdStore());
            assertEquals(kind.name(), CommandCode.BAD_SIGNATURE,
                    v.verify(vector.get("envelope").asText(), vector.get("given").get("deviceNumber").asText()).code);
        }
    }

    @Test
    public void malformedConfigIsABuildError() throws Exception {
        for (String bad : new String[]{"prod-a", "prod-a=!!!", "Prod-A=" + spki(TestSupport.newKeyPair()),
                "prod-a=" + Base64.getEncoder().encodeToString("junk".getBytes(StandardCharsets.UTF_8))}) {
            try {
                CommandKeyRing.fromConfig(bad, BuildKind.RELEASE);
                fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
        assertEquals(0, CommandKeyRing.fromConfig("", BuildKind.RELEASE).size());
        assertEquals(1, CommandKeyRing.forUnitTests(
                Collections.singletonMap("test-x", TestSupport.newKeyPair().getPublic())).size());
    }

    @Test
    public void thisBuildsConfigHoldsNoTestKey() throws Exception {
        BuildKind kind = BuildKind.fromConfig(BuildConfig.COMMAND_BUILD_KIND);
        assertTrue("build kind " + BuildConfig.COMMAND_BUILD_KIND, kind != null);
        CommandKeyRing ring = CommandKeyRing.fromConfig(BuildConfig.COMMAND_PUBLIC_KEYS, kind);
        assertFalse(ring.contains(TestSupport.contract().get("testKey").get("kid").asText()));
        for (String entry : BuildConfig.COMMAND_PUBLIC_KEYS.split(",")) {
            assertFalse("test key in the build config", entry.trim().startsWith("test-"));
        }
    }

    @Test
    public void mainSourcesAndGradleFilesHoldNoTestKey() throws Exception {
        JsonNode testKey = TestSupport.contract().get("testKey");
        String kid = testKey.get("kid").asText();
        String spki = testKey.get("spkiBase64").asText();
        File root = TestSupport.repositoryRoot();
        int scanned = 0;
        try (Stream<Path> files = Files.walk(new File(root, "app/src/main").toPath())) {
            for (Path p : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                String name = p.getFileName().toString();
                if (name.endsWith(".png") || name.endsWith(".webp") || name.endsWith(".jar") || name.endsWith(".so")) {
                    continue;
                }
                assertClean(p, kid, spki);
                scanned++;
            }
        }
        for (String f : new String[]{"app/build.gradle", "build.gradle", "gradle.properties"}) {
            File file = new File(root, f);
            if (file.isFile()) {
                assertClean(file.toPath(), kid, spki);
                scanned++;
            }
        }
        assertTrue("scanned " + scanned, scanned > 20);
    }

    private static void assertClean(Path p, String kid, String spki) throws IOException {
        String text = new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1);
        assertFalse(p + " mentions the test key id", text.contains(kid));
        assertFalse(p + " holds the test public key", text.contains(spki));
    }
}
