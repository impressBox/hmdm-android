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
package com.hmdm.launcher.impressbox.status;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class VpnStatusMapperTest {

    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void upWithFreshFileGivesStateAndHandshakeAge() {
        StatusSnapshot.Vpn v = VpnStatusMapper.map(true, true, "UP", true, NOW - 5_000, NOW - 48_000, NOW);
        assertEquals("up", v.state);
        assertEquals(Long.valueOf(48), v.handshakeAgeSec);
        assertEquals(true, v.enabled);
    }

    @Test
    public void upWithoutHandshakeHasNoAge() {
        StatusSnapshot.Vpn v = VpnStatusMapper.map(true, true, "UP", true, NOW - 5_000, 0, NOW);
        assertEquals("up", v.state);
        assertNull(v.handshakeAgeSec);
    }

    @Test
    public void handshakeInTheFutureIsIgnored() {
        StatusSnapshot.Vpn v = VpnStatusMapper.map(true, true, "UP", true, NOW - 5_000, NOW + 60_000, NOW);
        assertNull(v.handshakeAgeSec);
    }

    @Test
    public void staleFileMeansDownNotUp() {
        StatusSnapshot.Vpn v = VpnStatusMapper.map(true, true, "UP", true, NOW - VpnStatusMapper.STALE_FILE_MS - 1, NOW - 10_000, NOW);
        assertEquals("down", v.state);
        assertNull(v.handshakeAgeSec);
    }

    @Test
    public void downState() {
        assertEquals("down", VpnStatusMapper.map(true, true, "DOWN", true, NOW - 1_000, 0, NOW).state);
    }

    @Test
    public void notEnrolled() {
        assertEquals("notEnrolled", VpnStatusMapper.map(true, false, null, false, 0, 0, NOW).state);
    }

    @Test
    public void configuredButNoStatusFileYetIsConnecting() {
        assertEquals("connecting", VpnStatusMapper.map(true, true, null, true, 0, 0, NOW).state);
    }

    @Test
    public void disabledIsDown() {
        StatusSnapshot.Vpn v = VpnStatusMapper.map(false, true, "UP", true, NOW, NOW, NOW);
        assertEquals(false, v.enabled);
        assertEquals("down", v.state);
        assertNull(v.handshakeAgeSec);
    }
}
