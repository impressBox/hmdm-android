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
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Arrays;
import java.util.Map;

/** The exposure measurement against a fake adbd: it classifies the first reply and never sends a key. */
public class AdbExposureProbeTest {

    private FakeAdbd adbd;

    @Before
    public void start() throws Exception {
        adbd = new FakeAdbd();
    }

    @After
    public void stop() throws Exception {
        adbd.close();
    }

    // the fake counts what arrived after the client had closed; give it a moment
    private static void settle() throws InterruptedException {
        Thread.sleep(250);
    }

    @Test
    public void adbdThatAsksForAKeyIsKey() throws Exception {
        adbd.accepted = null;
        assertEquals(AdbExposureProbe.State.KEY, AdbExposureProbe.probe("127.0.0.1", adbd.port(), 1500));
        settle();
        assertEquals(0, adbd.publicKeysReceived.get());
        assertEquals(0, adbd.signaturesReceived.get());
    }

    @Test
    public void adbdThatAnswersWithoutAKeyIsNone() throws Exception {
        adbd.open = true;
        assertEquals(AdbExposureProbe.State.NONE, AdbExposureProbe.probe("127.0.0.1", adbd.port(), 1500));
        settle();
        assertEquals(0, adbd.publicKeysReceived.get());
        assertEquals(0, adbd.signaturesReceived.get());
        assertTrue("nothing but the banner may be sent, no service opened", adbd.services.isEmpty());
    }

    @Test
    public void aRefusedConnectionIsClosed() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort();
        }
        assertEquals(AdbExposureProbe.State.CLOSED, AdbExposureProbe.probe("127.0.0.1", port, 1500));
    }

    @Test
    public void silenceIsUnknownAndWithinTheBudget() throws Exception {
        adbd.silent = true;
        long t = System.nanoTime();
        assertEquals(AdbExposureProbe.State.UNKNOWN, AdbExposureProbe.probe("127.0.0.1", adbd.port(), 5000));
        long ms = (System.nanoTime() - t) / 1_000_000L;
        assertTrue("took " + ms + " ms", ms < AdbExposureProbe.PER_ADDRESS_MS + 500);
    }

    @Test
    public void garbageIsUnknown() throws Exception {
        adbd.garbage = true;
        assertEquals(AdbExposureProbe.State.UNKNOWN, AdbExposureProbe.probe("127.0.0.1", adbd.port(), 1500));
    }

    @Test
    public void firstReplyClassification() {
        assertEquals(AdbExposureProbe.State.UNKNOWN, AdbExposureProbe.classifyFirstReply(null));
        assertEquals(AdbExposureProbe.State.NONE,
                AdbExposureProbe.classifyFirstReply(new AdbPacket(AdbPacket.A_CNXN, AdbPacket.VERSION, 4096, null)));
        assertEquals(AdbExposureProbe.State.KEY,
                AdbExposureProbe.classifyFirstReply(new AdbPacket(AdbPacket.A_AUTH, AdbPacket.AUTH_TOKEN, 0, new byte[20])));
        // an AUTH packet that is not a token, or any other command, is not a measurement
        assertEquals(AdbExposureProbe.State.UNKNOWN,
                AdbExposureProbe.classifyFirstReply(new AdbPacket(AdbPacket.A_AUTH, AdbPacket.AUTH_SIGNATURE, 0, null)));
        assertEquals(AdbExposureProbe.State.UNKNOWN,
                AdbExposureProbe.classifyFirstReply(new AdbPacket(AdbPacket.A_OKAY, 1, 1, null)));
        assertEquals(AdbExposureProbe.State.UNKNOWN,
                AdbExposureProbe.classifyFirstReply(new AdbPacket(AdbPacket.A_CLSE, 1, 1, null)));
    }

    @Test
    public void severalAddressesAreMeasuredTogether() throws Exception {
        adbd.open = true;
        int closed;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closed = s.getLocalPort();
        }
        // the same fake answers on its port; the closed port gives closed
        Map<String, AdbExposureProbe.State> a = AdbExposureProbe.probeAll(Arrays.asList("127.0.0.1"), adbd.port(), 1500);
        assertEquals(AdbExposureProbe.State.NONE, a.get("127.0.0.1"));
        Map<String, AdbExposureProbe.State> b = AdbExposureProbe.probeAll(Arrays.asList("127.0.0.1"), closed, 1500);
        assertEquals(AdbExposureProbe.State.CLOSED, b.get("127.0.0.1"));
        assertTrue(AdbExposureProbe.probeAll(java.util.Collections.<String>emptyList(), 5555, 1500).isEmpty());
    }
}
