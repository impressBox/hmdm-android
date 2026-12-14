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
import static org.junit.Assert.assertNull;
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

/** The ADB client against a fake adbd on the loopback interface. */
public class AdbClientTest {

    private static KeyPair key;
    private static KeyPair other;

    private FakeAdbd adbd;

    @BeforeClass
    public static void keys() throws Exception {
        key = AdbKeys.generate();
        other = AdbKeys.generate();
    }

    @Before
    public void start() throws Exception {
        adbd = new FakeAdbd();
        // adbd reads the key from its adb_keys line, so the line format is part of the test
        adbd.accepted = AdbKeys.parsePublicKeyLine(AdbKeys.publicKeyLine((RSAPublicKey) key.getPublic(), "t"));
    }

    @After
    public void stop() throws Exception {
        adbd.close();
    }

    private AdbClient connect() throws AdbException {
        return AdbClient.connect("127.0.0.1", adbd.port(), key.getPrivate(), 1500);
    }

    @Test
    public void runsACommandWithShellV2() throws Exception {
        try (AdbClient c = connect()) {
            assertTrue(c.hasFeature("shell_v2"));
            ShellResult r = c.shell("echo hi", 5000, 1000);
            assertEquals(Integer.valueOf(0), r.exitCode);
            assertEquals("hi\n", r.text());
            assertFalse(r.truncated);
            assertFalse(r.timedOut);
            assertEquals(3, r.totalBytes);
        }
        assertEquals("shell,v2,raw:echo hi", adbd.services.get(0));
    }

    @Test
    public void runsACommandWithTheLegacyShell() throws Exception {
        adbd.shellV2 = false;
        try (AdbClient c = connect()) {
            assertFalse(c.hasFeature("shell_v2"));
            ShellResult r = c.shell("echo hi", 5000, 1000);
            assertEquals(Integer.valueOf(0), r.exitCode);
            // CR LF of the pty and the exit marker are gone
            assertEquals("hi\n", r.text());
            assertEquals(4, r.totalBytes); // raw pty bytes: "hi" CR LF
        }
        assertTrue(adbd.services.get(0).startsWith("shell:echo hi; echo \"[[IBX-EXIT:$?]]\""));
    }

    @Test
    public void exitCodeComesBackInBothProtocols() throws Exception {
        for (boolean v2 : new boolean[]{true, false}) {
            adbd.shellV2 = v2;
            try (AdbClient c = connect()) {
                ShellResult r = c.shell("fail", 5000, 1000);
                assertEquals("v2=" + v2, Integer.valueOf(3), r.exitCode);
                assertEquals("boom\n", r.text());
            }
        }
    }

    @Test
    public void outputIsCappedButCounted() throws Exception {
        for (boolean v2 : new boolean[]{true, false}) {
            adbd.shellV2 = v2;
            try (AdbClient c = connect()) {
                ShellResult r = c.shell("big", 10_000, 1000);
                assertEquals("v2=" + v2, 1000, r.output.length);
                assertEquals("v2=" + v2, 100_000, r.totalBytes);
                assertTrue(r.truncated);
                // the exit code is found after the cap too
                assertEquals(Integer.valueOf(0), r.exitCode);
            }
        }
    }

    @Test
    public void smallBlocksFromAdbdDoNotBreakTheStream() throws Exception {
        adbd.pieceBytes = 7;
        try (AdbClient c = connect()) {
            ShellResult r = c.shell("big", 20_000, 200_000);
            assertEquals(100_000, r.output.length);
            assertEquals(Integer.valueOf(0), r.exitCode);
            assertFalse(r.truncated);
        }
    }

    @Test
    public void aCommandThatDoesNotFinishTimesOut() throws Exception {
        try (AdbClient c = connect()) {
            long t = System.nanoTime();
            ShellResult r = c.shell("sleep", 300, 1000);
            assertTrue(r.timedOut);
            assertNull(r.exitCode);
            assertTrue((System.nanoTime() - t) / 1_000_000 < 3000);
        }
    }

    @Test
    public void aKeyAdbdDoesNotKnowIsUnauthorized() throws Exception {
        try {
            AdbClient.connect("127.0.0.1", adbd.port(), other.getPrivate(), 1500);
            fail();
        } catch (AdbException e) {
            assertEquals(AdbException.Kind.UNAUTHORIZED, e.kind);
        }
        assertTrue(adbd.authFailures.get() >= 1);
    }

    @Test
    public void adbdWithoutAnyKeyIsUnauthorized() throws Exception {
        adbd.accepted = null;
        try {
            connect();
            fail();
        } catch (AdbException e) {
            assertEquals(AdbException.Kind.UNAUTHORIZED, e.kind);
        }
    }

    @Test
    public void aClosedPortIsUnreachable() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort();
        }
        try {
            AdbClient.connect("127.0.0.1", port, key.getPrivate(), 500);
            fail();
        } catch (AdbException e) {
            assertEquals(AdbException.Kind.UNREACHABLE, e.kind);
        }
    }

    @Test
    public void aPortThatDoesNotAnswerIsUnreachable() throws Exception {
        adbd.silent = true;
        try {
            AdbClient.connect("127.0.0.1", adbd.port(), key.getPrivate(), 400);
            fail();
        } catch (AdbException e) {
            assertEquals(AdbException.Kind.UNREACHABLE, e.kind);
        }
    }
}
