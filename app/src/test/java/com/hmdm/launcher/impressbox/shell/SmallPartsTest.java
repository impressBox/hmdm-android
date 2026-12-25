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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandResult;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/** Packet framing, output cap, shell v2 decoding, allow-list and the small rules. */
public class SmallPartsTest {

    // ---- AdbPacket

    @Test
    public void packetRoundTrip() throws Exception {
        AdbPacket p = new AdbPacket(AdbPacket.A_WRTE, 5, 9, new byte[]{1, 2, 3});
        byte[] wire = p.encode();
        assertEquals(27, wire.length);
        // header words are little endian: command 'WRTE'
        assertEquals('W', wire[0]);
        assertEquals('R', wire[1]);
        AdbPacket q = AdbPacket.read(new ByteArrayInputStream(wire), 100);
        assertEquals(AdbPacket.A_WRTE, q.command);
        assertEquals(5, q.arg0);
        assertEquals(9, q.arg1);
        assertArrayEquals(new byte[]{1, 2, 3}, q.data);
    }

    @Test
    public void packetWithWrongMagicIsRefused() throws Exception {
        byte[] wire = new AdbPacket(AdbPacket.A_OKAY, 1, 2, null).encode();
        wire[20] ^= 1;
        try {
            AdbPacket.read(new ByteArrayInputStream(wire), 100);
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage().startsWith("bad packet"));
        }
    }

    @Test
    public void packetLongerThanTheLimitIsRefused() throws Exception {
        byte[] wire = new AdbPacket(AdbPacket.A_WRTE, 1, 2, new byte[50]).encode();
        try {
            AdbPacket.read(new ByteArrayInputStream(wire), 10);
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage().startsWith("bad packet"));
        }
    }

    // ---- OutputCollector

    @Test
    public void collectorKeepsTheHeadAndCountsTheRest() {
        OutputCollector c = new OutputCollector(10);
        c.append("hello ".getBytes(StandardCharsets.UTF_8), 0, 6);
        c.append("world and more".getBytes(StandardCharsets.UTF_8), 0, 14);
        assertEquals("hello worl", new String(c.bytes(), StandardCharsets.UTF_8));
        assertEquals(20, c.totalBytes());
        assertTrue(c.truncated());
        assertEquals("hello world and more", new String(c.tail(), StandardCharsets.UTF_8));
    }

    @Test
    public void collectorUnderTheCapIsNotTruncated() {
        OutputCollector c = new OutputCollector(100);
        c.append(new byte[]{1, 2, 3}, 0, 3);
        assertFalse(c.truncated());
        assertEquals(3, c.totalBytes());
        assertArrayEquals(new byte[]{1, 2, 3}, c.bytes());
    }

    @Test
    public void collectorTailKeepsOnlyTheLastBytes() {
        OutputCollector c = new OutputCollector(4);
        byte[] big = new byte[500];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i % 100);
        }
        c.append(big, 0, 300);
        c.append(big, 300, 200);
        assertEquals(500, c.totalBytes());
        assertEquals(4, c.bytes().length);
        assertEquals(OutputCollector.TAIL, c.tail().length);
        assertEquals(big[499], c.tail()[OutputCollector.TAIL - 1]);
        assertEquals(big[500 - OutputCollector.TAIL], c.tail()[0]);
    }

    @Test
    public void collectorDropTrailingShrinksTotalAndKept() {
        OutputCollector c = new OutputCollector(100);
        c.append("data[[END]]".getBytes(StandardCharsets.UTF_8), 0, 11);
        c.dropTrailing(7);
        assertEquals("data", new String(c.bytes(), StandardCharsets.UTF_8));
        assertEquals(4, c.totalBytes());
        assertFalse(c.truncated());
    }

    @Test
    public void collectorZeroCapKeepsNothingButCounts() {
        OutputCollector c = new OutputCollector(0);
        c.append(new byte[]{1, 2}, 0, 2);
        assertEquals(0, c.bytes().length);
        assertEquals(2, c.totalBytes());
        assertTrue(c.truncated());
    }

    // ---- ShellV2Decoder

    private static byte[] v2Stream() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        packet(o, 1, "abc".getBytes(StandardCharsets.UTF_8));
        packet(o, 2, "err".getBytes(StandardCharsets.UTF_8));
        packet(o, 1, new byte[0]);
        packet(o, 1, "def".getBytes(StandardCharsets.UTF_8));
        packet(o, 3, new byte[]{7});
        return o.toByteArray();
    }

    private static void packet(ByteArrayOutputStream o, int id, byte[] d) {
        o.write(id);
        o.write(d.length);
        o.write(0);
        o.write(0);
        o.write(0);
        o.write(d, 0, d.length);
    }

    @Test
    public void decoderGivesTheSameWhateverTheBlockSize() {
        byte[] stream = v2Stream();
        for (int block = 1; block <= stream.length; block++) {
            final StringBuilder text = new StringBuilder();
            final int[] exit = {-1};
            ShellV2Decoder d = new ShellV2Decoder(new ShellV2Decoder.Sink() {
                @Override
                public void data(int id, byte[] buf, int off, int len) {
                    text.append(id).append(new String(buf, off, len, StandardCharsets.UTF_8)).append('|');
                }

                @Override
                public void exit(int code) {
                    exit[0] = code;
                }
            });
            for (int off = 0; off < stream.length; off += block) {
                d.feed(stream, off, Math.min(block, stream.length - off));
            }
            assertEquals("block " + block, 7, exit[0]);
            // pieces differ with the block size, the bytes per stream do not
            String s = text.toString().replaceAll("\\|", "");
            assertTrue("block " + block + " " + s, s.replaceAll("[12]", "").equals("abcerrdef"));
        }
    }

    @Test
    public void decoderRefusesAnImpossibleLength() {
        ShellV2Decoder d = new ShellV2Decoder(new ShellV2Decoder.Sink() {
            @Override
            public void data(int id, byte[] buf, int off, int len) {
            }

            @Override
            public void exit(int code) {
            }
        });
        try {
            d.feed(new byte[]{1, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0x7f}, 0, 5);
            fail();
        } catch (IllegalStateException expected) {
            // not a shell stream
        }
    }

    // ---- client helpers

    @Test
    public void featuresAreParsedFromTheBanner() {
        assertTrue(AdbClient.parseFeatures("device::ro.product.name=x;features=shell_v2,cmd,stat_v2\0".getBytes(StandardCharsets.UTF_8))
                .contains("shell_v2"));
        assertTrue(AdbClient.parseFeatures("device::\0".getBytes(StandardCharsets.UTF_8)).isEmpty());
        assertFalse(AdbClient.parseFeatures("device::features=cmd\0".getBytes(StandardCharsets.UTF_8)).contains("shell_v2"));
    }

    @Test
    public void crLfBecomesLf() {
        assertEquals("a\nb\rc\n", new String(AdbClient.stripCr("a\r\nb\rc\r\n".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8));
    }

    // ---- allow-list

    private static final ExecAllowList LIST = new ExecAllowList("com.impressplayer");

    private static void yes(String c, ExecAllowList.Tier tier) {
        ExecAllowList.Decision d = LIST.check(c);
        assertTrue(c + ": " + d.reason, d.allowed);
        assertEquals(c, tier, d.tier);
    }

    private static void no(String c) {
        assertFalse(c, LIST.check(c).allowed);
    }

    @Test
    public void readCommandsOfTheContractAreAllowed() {
        for (String c : new String[]{"getprop", "getprop ro.build.version.sdk", "dumpsys meminfo", "logcat -d -t 500",
                "logcat -d -t 5000", "logcat -d -v threadtime -t 100", "pm list packages", "pm list packages -3",
                "pm path com.impressplayer", "ps -A", "df", "df -h", "ip addr", "ip route", "ping -c 3 10.0.0.1",
                "ping -c 1 example.com", "settings get global adb_enabled", "cat /proc/meminfo", "cat /proc/net/dev",
                "wm size", "uptime", "date"}) {
            yes(c, ExecAllowList.Tier.READ);
        }
    }

    @Test
    public void actCommandsNameOnlyThePlayerOfTheConfiguration() {
        yes("am force-stop com.impressplayer", ExecAllowList.Tier.ACT);
        yes("am start -n com.impressplayer/com.impressplayer.MainActivity", ExecAllowList.Tier.ACT);
        yes("input keyevent 4", ExecAllowList.Tier.ACT);
        no("am force-stop com.other.app");
        no("am force-stop com.impressplayerX");
        no("am start -n com.other/.Main");
        no("input keyevent KEYCODE_BACK");
    }

    @Test
    public void shellTricksAreRefusedBeforeAnyPattern() {
        for (String c : new String[]{"date; reboot", "date && reboot", "date | sh", "date `id`", "date $(id)", "date > /sdcard/x",
                "cat /proc/meminfo < /dev/null", "date\nreboot", "date\r", "date \\", "getprop 'x'", "getprop \"x\"",
                "getprop (x)", "logcat -d -t 500 &"}) {
            no(c);
        }
    }

    @Test
    public void whatIsNotListedIsRefused() {
        for (String c : new String[]{"", "reboot", "su", "su 0 id", "rm -rf /data", "pm uninstall com.impressplayer",
                "pm clear com.impressplayer", "pm install /sdcard/a.apk", "settings put global adb_enabled 1",
                "adb root", "cat /data/system/users/0.xml", "cat /proc/meminfo /etc/passwd", "date ", " date", "Date",
                "logcat -d -t 5001", "logcat -d -t 0", "logcat -d -t 05", "logcat -d", "logcat -t 100", "ping -c 6 10.0.0.1",
                "ping -c 3 -f 10.0.0.1", "dumpsys", "dumpsys meminfo -a", "id", "ls /sdcard", "cat /proc/self/environ",
                "ps -A -o x", "getprop ro.x y", "input keyevent 1000", "settings get cloud x", "wm size 100x100",
                "dateé"}) {
            no(c);
        }
        assertNull(LIST.check(null).tier);
        assertFalse(LIST.check(null).allowed);
    }

    @Test
    public void noPackageNameMeansNoActCommandThatNamesOne() {
        ExecAllowList l = new ExecAllowList("bad name; reboot");
        assertFalse(l.check("am force-stop bad name; reboot").allowed);
        assertFalse(l.check("am force-stop com.impressplayer").allowed);
        assertTrue(l.check("input keyevent 4").allowed);
    }

    // ---- ShellRules

    @Test
    public void remoteShellSettingIsOnOnlyForOnTrueOne() {
        for (String on : new String[]{"on", "ON", " true ", "1"}) {
            assertTrue(on, ShellRules.remoteShellOn(on));
        }
        for (String off : new String[]{null, "", "off", "false", "0", "yes", "enabled"}) {
            assertFalse(String.valueOf(off), ShellRules.remoteShellOn(off));
        }
    }

    @Test
    public void gateRefusesExecWhileRemoteShellIsOff() {
        CommandResult r = ShellRules.gate("exec", null);
        assertEquals(CommandCode.MANAGED_BY_CONFIG, r.code);
        assertTrue(r.message.contains("remote_shell"));
        assertNull(ShellRules.gate("exec", "on"));
        assertNull(ShellRules.gate("reboot", null));
        assertNull(ShellRules.gate("getCapabilities", null));
    }

    @Test
    public void portsListTheSystemPropertyFirst() {
        assertEquals(Arrays.asList(5555), ShellRules.ports(null));
        assertEquals(Arrays.asList(5555), ShellRules.ports(""));
        assertEquals(Arrays.asList(5555), ShellRules.ports("5555"));
        assertEquals(Arrays.asList(5556, 5555), ShellRules.ports("5556"));
        assertEquals(Arrays.asList(5555), ShellRules.ports("-1"));
        assertEquals(Arrays.asList(5555), ShellRules.ports("0"));
        assertEquals(Arrays.asList(5555), ShellRules.ports("70000"));
        assertEquals(Arrays.asList(5555), ShellRules.ports("abc"));
        assertEquals(Arrays.asList(5555), ShellRules.ports("123456"));
    }

    @Test
    public void packageNamesAreChecked() {
        assertTrue(ShellRules.safePackage("com.impressplayer"));
        assertFalse(ShellRules.safePackage("com.x; reboot"));
        assertFalse(ShellRules.safePackage(""));
        assertFalse(ShellRules.safePackage(null));
        assertFalse(ShellRules.safePackage("1abc"));
    }

    @Test
    public void headCutsAtALineEnd() {
        assertEquals("abc", ShellRules.head("abc", 10));
        assertEquals("aaaa\nbbbb", ShellRules.head("aaaa\nbbbb\ncccccccccc", 12));
        assertEquals("abcdefgh", ShellRules.head("abcdefghijklmnop", 8));
        List<Integer> unused = ShellRules.ports(null);
        assertEquals(1, unused.size());
    }

    // ---- getCapabilities reasons

    @Test
    public void capabilityReasonsFollowTheExecutorsOrder() {
        com.hmdm.launcher.impressbox.command.CommandPolicy.Entry exec =
                com.hmdm.launcher.impressbox.command.CommandPolicy.get("exec");
        com.hmdm.launcher.impressbox.command.CommandPolicy.Entry reboot =
                com.hmdm.launcher.impressbox.command.CommandPolicy.get("reboot");
        // no handler, old Android
        assertEquals("UNSUPPORTED", ShellRules.unavailableReason(exec, false, 30, true, AdbShell.Level.SHELL, true, "on"));
        assertEquals("UNSUPPORTED", ShellRules.unavailableReason(exec, true, 20, true, AdbShell.Level.SHELL, true, "on"));
        // the switch comes before the privilege
        assertEquals("MANAGED_BY_CONFIG", ShellRules.unavailableReason(exec, true, 30, true, AdbShell.Level.NONE, false, null));
        assertEquals("NEEDS_PRIVILEGE", ShellRules.unavailableReason(exec, true, 30, true, AdbShell.Level.NONE, false, "on"));
        assertNull(ShellRules.unavailableReason(exec, true, 30, true, AdbShell.Level.SHELL, false, "on"));
        assertNull(ShellRules.unavailableReason(exec, true, 30, false, AdbShell.Level.ROOT, false, "on"));
        assertEquals("NOT_DEVICE_OWNER", ShellRules.unavailableReason(reboot, true, 30, false, AdbShell.Level.SHELL, false, null));
        assertNull(ShellRules.unavailableReason(reboot, true, 30, true, AdbShell.Level.NONE, false, null));
    }

    // ---- local_shell_auto

    @Test
    public void localShellIsNotUsedByItselfUnlessSwitchedOn() {
        for (String off : new String[]{null, "", "off", "false", "0", "yes"}) {
            assertNull(off, ShellRules.byItself(off, () -> {
                throw new AssertionError("the local shell was touched");
            }));
        }
        for (String on : new String[]{"on", "true", "1", " ON "}) {
            assertEquals(on, "checked", ShellRules.byItself(on, () -> "checked"));
        }
    }

    @Test
    public void portIsUnprovenWithoutACheckWhenSwitchedOff() {
        assertEquals(AdbPortProof.State.UNPROVEN, AdbPortProof.judge(true,
                () -> ShellRules.byItself(null, () -> {
                    throw new AssertionError("cached check");
                }),
                () -> ShellRules.byItself("off", () -> {
                    throw new AssertionError("fresh check");
                })));
    }
}
