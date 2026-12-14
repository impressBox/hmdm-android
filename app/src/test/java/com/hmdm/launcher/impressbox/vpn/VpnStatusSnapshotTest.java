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

package com.hmdm.launcher.impressbox.vpn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Map;

public class VpnStatusSnapshotTest {

    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void upWithHandshakeAge() {
        VpnStatusSnapshot s = VpnStatusSnapshot.compute(NOW, true, true, "10.66.1.5/32", true, NOW - 5000, "UP",
                null, NOW - 53_000, true);
        assertEquals("up", s.state);
        assertEquals("10.66.1.5", s.address);
        assertEquals(Long.valueOf(48), s.handshakeAgeSec);
        Map<String, Object> m = s.toMap();
        assertEquals(true, m.get("enabled"));
        assertEquals("up", m.get("state"));
        assertEquals(48L, m.get("handshakeAgeSec"));
        assertEquals(true, m.get("alwaysOn"));
    }

    @Test
    public void notEnrolledWhenWantedButNoConfig() {
        VpnStatusSnapshot s = VpnStatusSnapshot.compute(NOW, true, false, null, false, 0, null, null, 0, false);
        assertEquals("notEnrolled", s.state);
        assertFalse(s.toMap().containsKey("address"));
        assertFalse(s.toMap().containsKey("handshakeAgeSec"));
    }

    @Test
    public void downWhenNotWantedAndConnectingWithoutStatus() {
        assertEquals("down", VpnStatusSnapshot.compute(NOW, false, false, null, false, 0, null, null, 0, false).state);
        assertEquals(false, VpnStatusSnapshot.compute(NOW, false, false, null, false, 0, null, null, 0, false).enabled);
        assertEquals("connecting", VpnStatusSnapshot.compute(NOW, true, true, "10.66.1.5", false, 0, null, null, 0,
                false).state);
    }

    @Test
    public void staleStatusOrErrorIsDown() {
        assertEquals("down", VpnStatusSnapshot.compute(NOW, true, true, "10.66.1.5", true,
                NOW - VpnEventRules.STATUS_STALE_MS - 1, "UP", null, NOW - 100_000, true).state);
        assertEquals("down", VpnStatusSnapshot.compute(NOW, true, true, "10.66.1.5", true, NOW, "UP", "boom", 0,
                true).state);
        assertEquals("down", VpnStatusSnapshot.compute(NOW, true, true, "10.66.1.5", true, NOW, "DOWN", null, 0,
                true).state);
    }

    @Test
    public void noHandshakeMeansNoAge() {
        assertNull(VpnStatusSnapshot.compute(NOW, true, true, "10.66.1.5", true, NOW, "UP", null, 0, true)
                .handshakeAgeSec);
    }

    @Test
    public void addressOfConfig() {
        String conf = "[Interface]\nPrivateKey = SECRET\nAddress = 10.66.1.5/32\nMTU = 1280\n";
        assertEquals("10.66.1.5/32", VpnStatusSnapshot.addressOf(conf));
        assertNull(VpnStatusSnapshot.addressOf(null));
        assertNull(VpnStatusSnapshot.addressOf("[Interface]\nPrivateKey = x\n"));
        assertEquals("10.0.0.2", VpnStatusSnapshot.compute(NOW, true, true,
                VpnStatusSnapshot.addressOf("Address=10.0.0.2"), false, 0, null, null, 0, false).address);
    }
}
