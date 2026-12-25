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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.AdbPolicy;
import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandCode;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

/** OnOffSetting, ProcNetTcp, DeadManRule, AdbSessionPlanner, HmdmContactStore, AdbSessionStore. */
public class SmallPureTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    // ---- OnOffSetting

    @Test
    public void onlyOnTrueAndOneAreOn() {
        for (String v : new String[]{"on", "ON", " On ", "true", "TRUE", "1"}) {
            assertTrue(v, OnOffSetting.isOn(v));
        }
        for (String v : new String[]{null, "", " ", "off", "0", "false", "yes", "enabled", "onn"}) {
            assertFalse(String.valueOf(v), OnOffSetting.isOn(v));
        }
    }

    // ---- ProcNetTcp

    private static final String TCP4 =
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
                    + "   0: 00000000:15B3 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 12345 1 0000000000000000 100 0 0 10 0\n"
                    + "   1: 0100007F:0BBA 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 22222 1 0000000000000000 100 0 0 10 0\n"
                    + "   2: 0A00000A:D2F0 0A000001:15B3 01 00000000:00000000 02:000A7BEC 00000000  1000        0 33333 2 0000000000000000 20 4 30 10 -1\n";
    private static final String TCP6 =
            "  sl  local_address                         remote_address                        st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
                    + "   0: 00000000000000000000000000000000:15B3 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 44444 1 0000000000000000 100 0 0 10 0\n";

    @Test
    public void listenSocketOnPort5555IsFound() {
        assertTrue(ProcNetTcp.listening(5555, TCP4, null));
        assertTrue("tcp6 only", ProcNetTcp.listening(5555, null, TCP6));
        assertTrue(ProcNetTcp.listening(5555, "", TCP6));
    }

    @Test
    public void aConnectionToPort5555IsNotAListener() {
        String onlyClient = TCP4.replace("0: 00000000:15B3 00000000:0000 0A", "0: 00000000:0016 00000000:0000 0A");
        assertFalse("line 2 is an established client (state 01) of a remote 15B3", ProcNetTcp.listening(5555, onlyClient));
    }

    @Test
    public void otherPortsAndUnreadableTablesAreNotListening() {
        assertFalse(ProcNetTcp.listening(5037, TCP4, TCP6));
        assertFalse(ProcNetTcp.listening(5555));
        assertFalse(ProcNetTcp.listening(5555, (String) null, (String) null));
        assertFalse(ProcNetTcp.listening(5555, "garbage\n\n  x y\n"));
        assertTrue(ProcNetTcp.listening(0x0BBA, TCP4));
    }

    // ---- DeadManRule

    private static final long NOW = 1_800_000_000_000L;
    private static final long H = 3600_000L;

    @Test
    public void deadManNeedsTheSettingOnDemandSixHoursOfUptimeSilenceAndAFailedAttempt() {
        assertTrue(DeadManRule.active(true, AdbPolicy.Mode.ON_DEMAND, 6 * H, 1));
        assertTrue(DeadManRule.active(true, AdbPolicy.Mode.ON_DEMAND, 30 * H, 7));
        assertFalse("5 h 59 min", DeadManRule.active(true, AdbPolicy.Mode.ON_DEMAND, 6 * H - 60_000, 1));
        assertFalse("no failed attempt: nothing known about HMDM", DeadManRule.active(true, AdbPolicy.Mode.ON_DEMAND, 30 * H, 0));
        assertFalse("setting off", DeadManRule.active(false, AdbPolicy.Mode.ON_DEMAND, 30 * H, 1));
        assertFalse("keep is open anyway", DeadManRule.active(true, AdbPolicy.Mode.KEEP, 30 * H, 1));
        assertFalse("off means off", DeadManRule.active(true, AdbPolicy.Mode.OFF, 30 * H, 1));
    }

    // ---- AdbSessionPlanner

    private static AdbSessionPlanner.Plan plan(boolean shell, AdbPolicy.Mode mode, int minutes, boolean open) {
        return AdbSessionPlanner.plan(shell, mode, minutes, open);
    }

    @Test
    public void minutesOutOfRangeIsABadArgument() {
        assertEquals(AdbSessionPlanner.Kind.BAD_ARGUMENT, plan(true, AdbPolicy.Mode.ON_DEMAND, 121, false).kind);
        assertEquals(CommandCode.BAD_ARGUMENT, plan(true, AdbPolicy.Mode.ON_DEMAND, -1, false).code);
        assertEquals(AdbSessionPlanner.Kind.OPEN, plan(true, AdbPolicy.Mode.ON_DEMAND, 120, false).kind);
        assertEquals(AdbSessionPlanner.Kind.OPEN, plan(true, AdbPolicy.Mode.ON_DEMAND, 1, false).kind);
    }

    @Test
    public void remoteShellOffIsManagedByConfigForEveryMode() {
        for (AdbPolicy.Mode m : AdbPolicy.Mode.values()) {
            AdbSessionPlanner.Plan p = plan(false, m, 30, false);
            assertEquals(m.value, CommandCode.MANAGED_BY_CONFIG, p.code);
            assertTrue(p.message.contains("remote_shell"));
        }
        assertEquals("a close with nothing open is gated too", CommandCode.MANAGED_BY_CONFIG,
                plan(false, AdbPolicy.Mode.ON_DEMAND, 0, false).code);
    }

    @Test
    public void adbModeOffIsRefusedKeepIsOkAndOnDemandOpens() {
        assertEquals(CommandCode.REFUSED, plan(true, AdbPolicy.Mode.OFF, 30, false).code);
        assertEquals(CommandCode.REFUSED, plan(true, AdbPolicy.Mode.OFF, 0, false).code);
        AdbSessionPlanner.Plan keep = plan(true, AdbPolicy.Mode.KEEP, 30, false);
        assertEquals(AdbSessionPlanner.Kind.ALREADY_ON, keep.kind);
        assertEquals(CommandCode.OK, keep.code);
        assertTrue(keep.message.contains("permanently on"));
        assertEquals(AdbSessionPlanner.Kind.ALREADY_ON, plan(true, AdbPolicy.Mode.KEEP, 0, false).kind);
        assertEquals(AdbSessionPlanner.Kind.OPEN, plan(true, AdbPolicy.Mode.ON_DEMAND, 30, true).kind);
    }

    @Test
    public void closeOfAnOpenSessionIsAlwaysAllowed() {
        for (AdbPolicy.Mode m : AdbPolicy.Mode.values()) {
            assertEquals(m.value, AdbSessionPlanner.Kind.CLOSE, plan(false, m, 0, true).kind);
            assertEquals(m.value, AdbSessionPlanner.Kind.CLOSE, plan(true, m, 0, true).kind);
        }
        assertEquals(AdbSessionPlanner.Kind.NOTHING_TO_CLOSE, plan(true, AdbPolicy.Mode.ON_DEMAND, 0, false).kind);
        assertEquals(CommandCode.OK, plan(true, AdbPolicy.Mode.ON_DEMAND, 0, false).code);
    }

    // ---- HmdmContactStore (silence by uptime, per boot)

    private static BootSnapshot boot(long count, long elapsedMs) {
        return new BootSnapshot(count, elapsedMs, NOW + elapsedMs, null);
    }

    @Test
    public void contactStoreStartsTheClockOnFirstReadAndKeepsItOnDisk() {
        File f = new File(tmp.getRoot(), "c.txt");
        assertEquals(0, new HmdmContactStore(f).silenceMs(boot(5, 40 * H)));
        // another process 7 hours later in the same boot: the start of the clock was kept
        assertEquals(7 * H, new HmdmContactStore(f).silenceMs(boot(5, 47 * H)));
    }

    @Test
    public void contactStoreCountsAnAnswerAndThrottlesWrites() throws Exception {
        File f = new File(tmp.getRoot(), "c.txt");
        HmdmContactStore s = new HmdmContactStore(f);
        s.touch(boot(5, 10 * H));
        s.touch(boot(5, 10 * H + 10_000)); // inside the minute: memory only
        assertEquals(20_000, s.silenceMs(boot(5, 10 * H + 30_000)));
        assertTrue(new String(Files.readAllBytes(f.toPath())).trim().startsWith("v2 5 " + (10 * H) + " "));
        s.touch(boot(5, 10 * H + 70_000));
        assertEquals(H, new HmdmContactStore(f).silenceMs(boot(5, 11 * H + 70_000)));
    }

    @Test
    public void aNewBootCountsSilenceFromItsOwnStartNotFromTheOldContact() {
        File f = new File(tmp.getRoot(), "c.txt");
        new HmdmContactStore(f).touch(boot(5, 100 * H));
        // power was off for a day: the new boot has 2 minutes of uptime, so 2 minutes of silence, not 24 hours
        assertEquals(120_000, new HmdmContactStore(f).silenceMs(boot(6, 120_000)));
        // no boot count on the ROM: uptime that went back shows the new boot
        File g = new File(tmp.getRoot(), "g.txt");
        new HmdmContactStore(g).touch(boot(-1, 100 * H));
        assertEquals(120_000, new HmdmContactStore(g).silenceMs(boot(-1, 120_000)));
    }

    @Test
    public void contactStoreIgnoresAnUnknownUptimeAndADamagedFile() throws Exception {
        File g = new File(tmp.getRoot(), "g.txt");
        new HmdmContactStore(g).touch(new BootSnapshot(5, -1, NOW, null)); // no uptime: not written
        assertFalse(g.exists());
        File f = new File(tmp.getRoot(), "c.txt");
        Files.write(f.toPath(), "junk".getBytes());
        assertEquals("damaged or older file starts again", 0, new HmdmContactStore(f).silenceMs(boot(5, 9 * H)));
        Files.write(f.toPath(), Long.toString(NOW).getBytes()); // the old wall-clock format
        assertEquals(0, new HmdmContactStore(f).silenceMs(boot(5, 9 * H)));
    }

    // ---- AdbSessionStore

    @Test
    public void sessionStoreRoundTripsAndClears() {
        AdbSessionStore st = new AdbSessionStore(new File(tmp.getRoot(), "adb/session.json"));
        assertNull(st.load());
        AdbSessionRecord r = new AdbSessionRecord("cmd-1", "jump:a", 1000, 2000, 3000, "cmd-2", 7, 500, 900);
        assertTrue(st.save(r));
        AdbSessionRecord back = new AdbSessionStore(new File(tmp.getRoot(), "adb/session.json")).load();
        assertEquals("cmd-1", back.cmdId);
        assertEquals("jump:a", back.actor);
        assertEquals(1000, back.openedAtMs);
        assertEquals(2000, back.expiresAtMs);
        assertEquals(3000, back.expiresElapsedMs);
        assertEquals("cmd-2", back.lastCmdId);
        assertEquals(7, back.bootCount);
        assertEquals(500, back.markerElapsedMs);
        assertEquals(900, back.markerWallMs);
        st.clear();
        assertNull(st.load());
    }

    @Test
    public void damagedSessionFileMeansNoSession() throws Exception {
        File f = new File(tmp.getRoot(), "session.json");
        for (String text : new String[]{"", "not json", "[]", "{}", "{\"cmdId\":\"x\"}", "{\"expiresAtMs\":\"soon\",\"cmdId\":\"x\"}"}) {
            Files.write(f.toPath(), text.getBytes());
            assertNull(text, new AdbSessionStore(f).load());
        }
    }

    @Test
    public void expiryUsesTheWallClockAndInsideTheSameBootTheUptimeToo() {
        AdbSessionRecord r = new AdbSessionRecord("c", "a", 0, 10_000, 5_000, "c", 1, 0, 1);
        assertFalse(r.expired(9_999, 4_999, true));
        assertTrue(r.expired(10_000, 0, true));
        assertTrue("clock stepped back, uptime says over", r.expired(0, 5_000, true));
        assertFalse("uptime means nothing across a boot", r.expired(0, 5_000, false));
    }
}
