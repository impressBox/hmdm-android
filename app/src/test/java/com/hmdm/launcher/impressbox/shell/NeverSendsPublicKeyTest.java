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
package com.hmdm.launcher.impressbox.shell;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The rule: the launcher offers its public key to adbd (AUTH type 3) only on an explicit operator command, never by itself.
 * On a device whose adbd checks keys an unknown key makes the screen show "Allow USB debugging?". The automatic paths
 * (client handshake, the privilege probe the status heartbeat and the keeper use, the peer proof, the exposure measurement)
 * must therefore leave the key at home. There is no explicit "trust" path yet; when one is added it must be reachable only
 * from an operator command and this test is changed on purpose, naming that path.
 */
public class NeverSendsPublicKeyTest {

    private static KeyPair key;
    private static KeyPair other;
    private FakeAdbd adbd;
    private final AtomicLong now = new AtomicLong(1_000_000);

    @BeforeClass
    public static void keys() throws Exception {
        key = AdbKeys.generate();
        other = AdbKeys.generate();
    }

    @Before
    public void start() throws Exception {
        adbd = new FakeAdbd();
    }

    @After
    public void stop() throws Exception {
        adbd.close();
    }

    private static void settle() throws InterruptedException {
        Thread.sleep(250);
    }

    @Test
    public void theClientAnswersATokenOnlyWithASignature() throws Exception {
        adbd.accepted = AdbKeys.parsePublicKeyLine(
                AdbKeys.publicKeyLine((java.security.interfaces.RSAPublicKey) key.getPublic(), "t"));
        try (AdbClient c = AdbClient.connect("127.0.0.1", adbd.port(), key.getPrivate(), 1500)) {
            assertTrue(c.hasFeature("shell_v2"));
        }
        settle();
        assertEquals(1, adbd.signaturesReceived.get());
        assertEquals(0, adbd.publicKeysReceived.get());
    }

    @Test
    public void anUnknownKeyIsUnauthorizedAndTheKeyIsNotOffered() throws Exception {
        adbd.accepted = AdbKeys.parsePublicKeyLine(
                AdbKeys.publicKeyLine((java.security.interfaces.RSAPublicKey) key.getPublic(), "t"));
        try {
            AdbClient.connect("127.0.0.1", adbd.port(), other.getPrivate(), 1500);
            fail();
        } catch (AdbException e) {
            assertEquals(AdbException.Kind.UNAUTHORIZED, e.kind);
        }
        settle();
        assertTrue(adbd.authFailures.get() >= 1);
        assertEquals(0, adbd.publicKeysReceived.get());
    }

    @Test
    public void thePrivilegeProbeNeverOffersTheKey() throws Exception {
        adbd.accepted = null; // adbd trusts nobody
        AdbShell shell = new AdbShell("127.0.0.1", () -> Arrays.asList(adbd.port()), () -> other.getPrivate(), now::get);
        assertEquals(AdbShell.Status.UNAUTHORIZED, shell.probeNow().status);
        assertEquals(AdbShell.Status.UNAUTHORIZED, shell.probe().status);
        settle();
        assertEquals(0, adbd.publicKeysReceived.get());
    }

    @Test
    public void theExposureMeasurementSendsNothingButTheBanner() throws Exception {
        adbd.accepted = null;
        assertEquals(AdbExposureProbe.State.KEY, AdbExposureProbe.probe("127.0.0.1", adbd.port(), 1500));
        settle();
        assertEquals(0, adbd.publicKeysReceived.get());
        assertEquals(0, adbd.signaturesReceived.get());
    }

    @Test
    public void onlyThePacketClassNamesTheKeyOfferingType() throws IOException {
        // Structural guard: no production code builds an AUTH type 3 packet (the constant is only defined in AdbPacket).
        Path root = Paths.get("src/main/java");
        if (!Files.isDirectory(root)) {
            root = Paths.get("app/src/main/java");
        }
        assertTrue("main sources not found from " + new File(".").getAbsolutePath(), Files.isDirectory(root));
        List<Path> users;
        try (Stream<Path> s = Files.walk(root)) {
            users = s.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try {
                    return new String(Files.readAllBytes(p), StandardCharsets.UTF_8).contains("AUTH_RSAPUBLICKEY");
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }).collect(Collectors.toList());
        }
        assertEquals("only AdbPacket may name AUTH_RSAPUBLICKEY, got " + users, 1, users.size());
        assertTrue(users.get(0).endsWith("AdbPacket.java"));
        assertFalse(users.isEmpty());
    }
}
