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

import java.net.InetAddress;
import java.net.ServerSocket;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/** The privilege check and the cache of {@link AdbShell}, against a fake adbd. */
public class AdbShellTest {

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
        adbd.accepted = (RSAPublicKey) key.getPublic();
    }

    @After
    public void stop() throws Exception {
        adbd.close();
    }

    private AdbShell shell(KeyPair k, int... ports) {
        Integer[] boxed = new Integer[ports.length];
        for (int i = 0; i < ports.length; i++) {
            boxed[i] = ports[i];
        }
        return new AdbShell("127.0.0.1", () -> Arrays.asList(boxed), () -> k.getPrivate(), now::get);
    }

    private static int closedPort() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return s.getLocalPort();
        }
    }

    @Test
    public void uid2000IsTheShellLevel() throws Exception {
        AdbShell.Probe p = shell(key, adbd.port()).probe();
        assertEquals(AdbShell.Status.OK, p.status);
        assertEquals(AdbShell.Level.SHELL, p.level);
        assertEquals(2000, p.uid);
        assertEquals(adbd.port(), p.port);
    }

    @Test
    public void uid0IsRoot() throws Exception {
        adbd.uid = "0";
        AdbShell.Probe p = shell(key, adbd.port()).probe();
        assertEquals(AdbShell.Level.ROOT, p.level);
        assertEquals(AdbShell.Status.OK, p.status);
    }

    @Test
    public void anyOtherUidIsNotAShellLevel() throws Exception {
        adbd.uid = "10042";
        AdbShell.Probe p = shell(key, adbd.port()).probe();
        assertEquals(AdbShell.Level.NONE, p.level);
        assertEquals(AdbShell.Status.ERROR, p.status);
        assertEquals(10042, p.uid);
    }

    @Test
    public void garbageInsteadOfAUidIsNotAShellLevel() throws Exception {
        adbd.uid = "not a number";
        AdbShell.Probe p = shell(key, adbd.port()).probe();
        assertEquals(AdbShell.Level.NONE, p.level);
        assertEquals(-1, p.uid);
    }

    @Test
    public void unknownKeyIsUnauthorized() throws Exception {
        AdbShell.Probe p = shell(other, adbd.port()).probe();
        assertEquals(AdbShell.Status.UNAUTHORIZED, p.status);
        assertEquals(AdbShell.Level.NONE, p.level);
    }

    @Test
    public void closedPortIsUnreachable() throws Exception {
        AdbShell.Probe p = shell(key, closedPort()).probe();
        assertEquals(AdbShell.Status.UNREACHABLE, p.status);
        assertEquals(AdbShell.Level.NONE, p.level);
    }

    @Test
    public void theNextPortIsTriedWhenTheFirstIsClosed() throws Exception {
        AdbShell.Probe p = shell(key, closedPort(), adbd.port()).probe();
        assertEquals(AdbShell.Status.OK, p.status);
        assertEquals(adbd.port(), p.port);
    }

    @Test
    public void anUnauthorizedPortIsReportedEvenWhenALaterPortIsClosed() throws Exception {
        AdbShell.Probe p = shell(other, adbd.port(), closedPort()).probe();
        assertEquals(AdbShell.Status.UNAUTHORIZED, p.status);
    }

    @Test
    public void aGoodCheckIsKeptForTwoMinutes() throws Exception {
        AdbShell s = shell(key, adbd.port());
        s.probe();
        int after = adbd.connections.get();
        now.addAndGet(AdbShell.OK_TTL_MS - 1);
        s.probe();
        assertEquals(after, adbd.connections.get());
        now.addAndGet(2);
        s.probe();
        assertTrue(adbd.connections.get() > after);
    }

    @Test
    public void aFailedCheckIsKeptShortAndThenAdbOpeningIsSeen() throws Exception {
        adbd.accepted = null; // ADB "closed" for this key
        AdbShell s = shell(key, adbd.port());
        assertEquals(AdbShell.Status.UNAUTHORIZED, s.probe().status);
        adbd.accepted = (RSAPublicKey) key.getPublic();
        now.addAndGet(AdbShell.FAIL_TTL_MS - 1);
        assertEquals(AdbShell.Status.UNAUTHORIZED, s.probe().status);
        now.addAndGet(2);
        assertEquals(AdbShell.Status.OK, s.probe().status);
    }

    @Test
    public void runGivesTheOutput() throws Exception {
        AdbShell s = shell(key, adbd.port());
        ShellResult r = s.run("echo hi", 5000, 1000);
        assertEquals("hi\n", r.text());
        assertEquals(Integer.valueOf(0), r.exitCode);
    }

    @Test
    public void runWithoutAShellLevelSaysWhy() throws Exception {
        AdbShell s = shell(other, adbd.port());
        try {
            s.run("echo hi", 5000, 1000);
            fail();
        } catch (AdbException e) {
            assertEquals(AdbException.Kind.UNAUTHORIZED, e.kind);
        }
        AdbShell closed = shell(key, closedPort());
        try {
            closed.run("echo hi", 5000, 1000);
            fail();
        } catch (AdbException e) {
            assertEquals(AdbException.Kind.UNREACHABLE, e.kind);
        }
    }

    @Test
    public void aBrokenKeyDoesNotThrowOutOfTheProbe() throws Exception {
        AdbShell s = new AdbShell("127.0.0.1", () -> Arrays.asList(adbd.port()), () -> {
            throw new IllegalStateException("no key");
        }, now::get);
        assertEquals(AdbShell.Status.ERROR, s.probe().status);
    }

    private AdbShell provedShell(KeyPair k, int port) {
        return new AdbShell("127.0.0.1", () -> Arrays.asList(port), () -> k.getPrivate(), now::get, name -> adbd.settings.get(name));
    }

    @Test
    public void aRealPeerPassesTheProofAndLeavesNothingBehind() throws Exception {
        AdbShell.Probe p = provedShell(key, adbd.port()).probe();
        assertEquals(AdbShell.Status.OK, p.status);
        assertEquals(AdbShell.Level.SHELL, p.level);
        assertTrue(adbd.settings.isEmpty());
        assertTrue(adbd.services.stream().anyMatch(s -> s.contains("settings put global impressbox_peer_proof ")));
        assertTrue(adbd.services.stream().anyMatch(s -> s.contains("settings delete global impressbox_peer_proof")));
    }

    @Test
    public void aPeerThatCannotWriteSettingsIsUntrustedAndGetsNoLevel() throws Exception {
        adbd.uid = "0";
        adbd.ignoreSettingsWrites = true;
        AdbShell s = provedShell(key, adbd.port());
        AdbShell.Probe p = s.probe();
        assertEquals(AdbShell.Status.UNTRUSTED, p.status);
        assertEquals(AdbShell.Level.NONE, p.level);
        assertEquals("untrusted", p.status.name().toLowerCase(java.util.Locale.ROOT));
        try {
            s.run("echo hi", 5000, 1000);
            fail();
        } catch (AdbException e) {
            assertEquals(AdbException.Kind.PROTOCOL, e.kind);
        }
        assertFalse(adbd.services.stream().anyMatch(x -> x.contains("echo hi")));
    }

    @Test
    public void anUntrustedPortDoesNotHideATrustedOne() throws Exception {
        try (FakeAdbd impostor = new FakeAdbd()) {
            impostor.accepted = (RSAPublicKey) key.getPublic();
            impostor.ignoreSettingsWrites = true;
            AdbShell s = new AdbShell("127.0.0.1", () -> Arrays.asList(impostor.port(), adbd.port()),
                    () -> key.getPrivate(), now::get, name -> adbd.settings.get(name));
            AdbShell.Probe p = s.probe();
            // the reader looks at the real system (adbd's map): the impostor wrote nothing there, the real one did
            assertEquals(AdbShell.Status.OK, p.status);
            assertEquals(adbd.port(), p.port);
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void theProofReaderIsRequired() {
        new AdbShell("127.0.0.1", () -> Arrays.asList(1), () -> key.getPrivate(), now::get, null);
    }
}
