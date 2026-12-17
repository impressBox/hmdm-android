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
package com.hmdm.launcher.impressbox.adb;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class ProcNetTcpForeignTest {

    private static final int ME = 10123;
    private static final List<Integer> PORTS = Arrays.asList(5555);
    private static final String HEADER =
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n";

    // 5555 = 0x15B3
    private static String line(String local, String remote, String st, int uid) {
        return "   0: " + local + " " + remote + " " + st + " 00000000:00000000 00:00000000 00000000 " + uid
                + "        0 12345 1 0000000000000000 100 0 0 10 0\n";
    }

    @Test
    public void emptyAndNullTablesAreNotForeign() {
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS));
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS, null, null));
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS, HEADER, ""));
    }

    @Test
    public void launcherOwnClientEndIsNotForeign() {
        String t = HEADER + line("0100007F:C350", "0100007F:15B3", "01", ME)
                + line("0100007F:15B3", "0100007F:C350", "01", 2000);
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS, t));
    }

    @Test
    public void otherUidClientEndIsForeign() {
        String t = HEADER + line("0100007F:C351", "0100007F:15B3", "01", 10999);
        assertTrue(ProcNetTcp.foreignSession(ME, PORTS, t));
    }

    @Test
    public void lanPeerAtTheAdbdEndIsForeign() {
        // adbd (uid 2000) holds a connection from 192.0.2.7 (0702000C... little-endian: C0.00.02.07)
        String t = HEADER + line("0A02000C:15B3", "070200C0:D431", "01", 2000);
        assertTrue(ProcNetTcp.foreignSession(ME, PORTS, t));
    }

    @Test
    public void launcherConnectingToItsOwnLanAddressIsNotForeign() {
        String t = HEADER + line("0A02000C:D431", "0A02000C:15B3", "01", ME)
                + line("0A02000C:15B3", "0A02000C:D431", "01", 2000);
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS, t));
    }

    @Test
    public void onlyEstablishedLinesCount() {
        String t = HEADER + line("0100007F:C351", "0100007F:15B3", "06", 10999)
                + line("00000000:15B3", "00000000:0000", "0A", 2000)
                + line("0A02000C:15B3", "070200C0:D431", "08", 2000);
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS, t));
    }

    @Test
    public void otherPortsAreIgnored() {
        String t = HEADER + line("0100007F:C351", "0100007F:1F90", "01", 10999)
                + line("0A02000C:1F90", "070200C0:D431", "01", 10999);
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS, t));
    }

    @Test
    public void ipv6TableLoopbackAndMappedPeers() {
        String lo6 = "00000000000000000000000001000000";
        String mapped = "0000000000000000FFFF00000100007F";
        String lan6 = "20010DB8000000000000000000000007"; // not a real byte order, only "not loopback"
        String t = HEADER + line(lo6 + ":15B3", lo6 + ":C350", "01", 2000)
                + line(mapped + ":15B3", mapped + ":C351", "01", 2000);
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS, t));
        t += line("0000000000000000FFFF00000A02000C:15B3", "0000000000000000FFFF0000070200C0:D431", "01", 2000);
        assertTrue(ProcNetTcp.foreignSession(ME, PORTS, t));
        assertTrue(ProcNetTcp.foreignSession(ME, PORTS, HEADER + line(lan6 + ":15B3", lan6 + ":D431", "01", 2000)));
    }

    @Test
    public void damagedLinesAreSkipped() {
        String t = "garbage\n   0: zz\n" + HEADER + "   1: 0100007F:C350 0100007F:15B3 01 x\n";
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS, t));
    }

    @Test
    public void asecondAdbPortIsHonoured() {
        String t = HEADER + line("0100007F:C351", "0100007F:15B4", "01", 10999); // 5556
        assertFalse(ProcNetTcp.foreignSession(ME, PORTS, t));
        assertTrue(ProcNetTcp.foreignSession(ME, Arrays.asList(5556, 5555), t));
    }
}
