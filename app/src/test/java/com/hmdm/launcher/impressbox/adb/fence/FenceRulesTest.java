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
package com.hmdm.launcher.impressbox.adb.fence;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class FenceRulesTest {

    private static FenceRules.Params params(FenceMode mode, List<Integer> ports, List<String> deny) {
        return new FenceRules.Params(mode, ports, 47155, 47156, 10123, "10.67.0.0/24", deny);
    }

    private static String lines(String... l) {
        StringBuilder b = new StringBuilder();
        for (String s : l) {
            b.append(s).append('\n');
        }
        return b.toString();
    }

    @Test
    public void goldenV4WithTheJumpHostExcluded() {
        String expected = lines(
                "*filter",
                ":ibx_adb_in - [0:0]",
                ":ibx_adb_out - [0:0]",
                "-A ibx_adb_in -i lo -p tcp --dport 47155 -j REJECT --reject-with tcp-reset",
                "-A ibx_adb_in -i lo -j RETURN",
                "-A ibx_adb_in -s 192.0.2.9 -j DROP",
                "-A ibx_adb_in -i tun+ -s 10.67.0.0/24 -j RETURN",
                "-A ibx_adb_in -j DROP",
                "-A ibx_adb_out -p tcp --dport 47156 -m owner --uid-owner 10123 -j REJECT",
                "-A ibx_adb_out -m owner --uid-owner 0 -j RETURN",
                "-A ibx_adb_out -m owner --uid-owner 2000 -j RETURN",
                "-A ibx_adb_out -m owner --uid-owner 10123 -j RETURN",
                "-A ibx_adb_out -j REJECT",
                "COMMIT");
        assertEquals(expected, FenceRules.restoreV4(params(FenceMode.ON, Arrays.asList(5555),
                Arrays.asList("192.0.2.9"))));
    }

    @Test
    public void goldenV4WithoutAJumpHost() {
        String text = FenceRules.restoreV4(params(FenceMode.ON, Arrays.asList(5555), Collections.<String>emptyList()));
        assertFalse(text.contains("-s 192"));
        assertTrue(text.contains("-A ibx_adb_in -i tun+ -s 10.67.0.0/24 -j RETURN\n-A ibx_adb_in -j DROP\n"));
        assertEquals(1, count(text, "-j DROP"));
    }

    @Test
    public void goldenV6DropsEverythingToTheAdbdPortsLoopbackIncluded() {
        String expected = lines(
                "*filter",
                ":ibx_adb_in6 - [0:0]",
                "-A ibx_adb_in6 -i lo -p tcp --dport 47155 -j REJECT --reject-with tcp-reset",
                "-A ibx_adb_in6 -j DROP",
                "COMMIT");
        assertEquals(expected, FenceRules.restoreV6(params(FenceMode.ON, Arrays.asList(5555), new ArrayList<String>())));
    }

    @Test
    public void goldenWatchRefusesNothingExceptTheCanaries() {
        String v4 = FenceRules.restoreV4(params(FenceMode.WATCH, Arrays.asList(5555), Arrays.asList("192.0.2.9")));
        String expected = lines(
                "*filter",
                ":ibx_adb_in - [0:0]",
                ":ibx_adb_out - [0:0]",
                "-A ibx_adb_in -i lo -p tcp --dport 47155 -j REJECT --reject-with tcp-reset",
                "-A ibx_adb_in -i lo -j RETURN",
                "-A ibx_adb_in -s 192.0.2.9 -m limit --limit 6/min -j LOG --log-prefix \"ibx_adb_in: \"",
                "-A ibx_adb_in -s 192.0.2.9 -j RETURN",
                "-A ibx_adb_in -i tun+ -s 10.67.0.0/24 -j RETURN",
                "-A ibx_adb_in -m limit --limit 6/min -j LOG --log-prefix \"ibx_adb_in: \"",
                "-A ibx_adb_in -j RETURN",
                "-A ibx_adb_out -p tcp --dport 47156 -m owner --uid-owner 10123 -j REJECT",
                "-A ibx_adb_out -m owner --uid-owner 0 -j RETURN",
                "-A ibx_adb_out -m owner --uid-owner 2000 -j RETURN",
                "-A ibx_adb_out -m owner --uid-owner 10123 -j RETURN",
                "-A ibx_adb_out -m limit --limit 6/min -j LOG --log-uid --log-prefix \"ibx_adb_out: \"",
                "-A ibx_adb_out -j RETURN",
                "COMMIT");
        assertEquals(expected, v4);
        assertFalse(v4.contains("DROP"));
        // the canary REJECTs are the only refusals, and they stay in watch
        assertEquals(2, count(v4, "-j REJECT"));
        String v6 = FenceRules.restoreV6(params(FenceMode.WATCH, Arrays.asList(5555), new ArrayList<String>()));
        assertFalse(v6.contains("DROP"));
        assertEquals(1, count(v6, "-j REJECT"));
    }

    private static String deleteLoop(String ipt, String hook, String chain) {
        return lines(
                "i=0",
                "while [ $i -lt 20 ] && " + ipt + " -w -S " + hook + " 2>/dev/null | grep -q -- '-j " + chain + "$'; do",
                "  i=$((i+1))",
                "  spec=$(" + ipt + " -w -S " + hook + " | grep -- '-j " + chain + "$' | head -n 1 | sed 's/^-A /-D /')",
                "  " + ipt + " -w $spec",
                "done");
    }

    @Test
    public void applyScriptLoadsV4ThenReplacesTheV4JumpsThenV6() {
        String s = FenceRules.applyScript(params(FenceMode.ON, Arrays.asList(5555), new ArrayList<String>()));
        assertTrue(s.startsWith("set -e\niptables-restore -w --noflush <<'IBX_FENCE_V4_EOF'\n*filter\n"));
        String afterV4 = s.substring(s.indexOf("IBX_FENCE_V4_EOF\n"));
        String expected = lines("IBX_FENCE_V4_EOF")
                + deleteLoop("iptables", "INPUT", "ibx_adb_in")
                + lines("iptables -w -I INPUT 1 -p tcp -m multiport --dports 5555,47155 -j ibx_adb_in")
                + deleteLoop("iptables", "OUTPUT", "ibx_adb_out")
                + lines("iptables -w -I OUTPUT 1 -o lo -p tcp -m multiport --dports 5555,47156 -j ibx_adb_out",
                "echo ibx_v4_done",
                "ip6tables-restore -w --noflush <<'IBX_FENCE_V6_EOF'");
        assertTrue(afterV4, afterV4.startsWith(expected));
        String v6 = s.substring(s.indexOf("IBX_FENCE_V6_EOF\n"));
        assertEquals(lines("IBX_FENCE_V6_EOF")
                + deleteLoop("ip6tables", "INPUT", "ibx_adb_in6")
                + lines("ip6tables -w -I INPUT 1 -p tcp -m multiport --dports 5555,47155 -j ibx_adb_in6"), v6);
        // every call that talks to the packet filter waits for the lock
        for (String l : s.split("\n")) {
            if (l.startsWith("iptables") || l.startsWith("ip6tables")) {
                assertTrue(l, l.contains(" -w "));
            }
        }
    }

    @Test
    public void v4IsCompleteBeforeV6IsTouched() {
        String s = FenceRules.applyScript(params(FenceMode.ON, Arrays.asList(5555), new ArrayList<String>()));
        int v4Restore = s.indexOf("iptables-restore");
        int v4In = s.indexOf("iptables -w -I INPUT 1");
        int v4Out = s.indexOf("iptables -w -I OUTPUT 1");
        int done = s.indexOf("echo ibx_v4_done");
        int v6Restore = s.indexOf("ip6tables-restore");
        int v6Jump = s.indexOf("ip6tables -w -I INPUT 1");
        assertTrue(v4Restore >= 0 && v4Restore < v4In && v4In < v4Out && v4Out < done && done < v6Restore
                && v6Restore < v6Jump);
        // nothing of v6 before the marker
        assertFalse(s.substring(0, done).contains("ip6tables"));
    }

    @Test
    public void everyApplyDeletesTheOldJumpsByTargetAndInsertsAtPositionOne() {
        String s = FenceRules.applyScript(params(FenceMode.ON, Arrays.asList(5555), new ArrayList<String>()));
        // no "check, then insert only if missing": a jump that is not at position 1 or has old ports cannot stay
        assertFalse(s.contains(" -C "));
        for (String chain : new String[]{"ibx_adb_in", "ibx_adb_out", "ibx_adb_in6"}) {
            int del = s.indexOf("-j " + chain + "$' | head");
            int ins = s.indexOf(" -I ", del);
            assertTrue(chain, del > 0 && ins > del);
        }
        assertEquals(3, count(s, " -I "));
        // a strict delete: a failing one stops the script (it runs under set -e), no "|| break"
        assertFalse(s.contains("|| break"));
    }

    @Test
    public void aChangedPortListReplacesTheOldJumpInTheSameScript() {
        String oldPorts = FenceRules.applyScript(params(FenceMode.ON, Arrays.asList(5555), new ArrayList<String>()));
        String newPorts = FenceRules.applyScript(params(FenceMode.ON, Arrays.asList(5556, 5555), new ArrayList<String>()));
        // the delete loop is the same text for both: it finds the jump by its target, not by its ports
        assertTrue(oldPorts.contains(deleteLoop("iptables", "INPUT", "ibx_adb_in")));
        assertTrue(newPorts.contains(deleteLoop("iptables", "INPUT", "ibx_adb_in")));
        assertTrue(newPorts.indexOf("-j ibx_adb_in$' | head") < newPorts.indexOf("--dports 5556,5555,47155 -j ibx_adb_in\n"));
    }

    @Test
    public void extraAdbdPortsGoIntoEveryJump() {
        String s = FenceRules.applyScript(params(FenceMode.ON, Arrays.asList(5556, 5555), new ArrayList<String>()));
        assertTrue(s.contains("-m multiport --dports 5556,5555,47155 -j ibx_adb_in\n"));
        assertTrue(s.contains("-m multiport --dports 5556,5555,47156 -j ibx_adb_out\n"));
        assertTrue(s.contains("-m multiport --dports 5556,5555,47155 -j ibx_adb_in6\n"));
    }

    @Test
    public void sameInputGivesTheSameScript() {
        FenceRules.Params p = params(FenceMode.ON, Arrays.asList(5555), Arrays.asList("192.0.2.9"));
        assertEquals(FenceRules.applyScript(p), FenceRules.applyScript(p));
        // loaded whole: the chains are declared in the restore text, so a second run refills them
        assertTrue(FenceRules.restoreV4(p).contains(":ibx_adb_in - [0:0]"));
        assertEquals(0, count(FenceRules.restoreV4(p), "-F"));
    }

    @Test
    public void removeScriptRemovesJumpsThenChainsThenChecksItsOwnResult() {
        String s = FenceRules.removeScript();
        for (String chain : new String[]{"ibx_adb_in", "ibx_adb_out", "ibx_adb_in6"}) {
            assertTrue(chain, s.contains("-F " + chain + " 2>/dev/null || true"));
            assertTrue(chain, s.contains("-X " + chain + " 2>/dev/null || true"));
            assertTrue(chain, s.indexOf("-j " + chain + "$' | head") < s.indexOf("-F " + chain));
            // the check at the end lists the jump and the chain and fails when either is still there
            assertTrue(chain, s.indexOf("-F " + chain) < s.indexOf("-L " + chain + " -n >/dev/null 2>&1 && rc=1"));
        }
        assertTrue(s.contains("iptables -w -S INPUT 2>/dev/null | grep -q -- '-j ibx_adb_in$' && rc=1\n"));
        assertTrue(s.contains("iptables -w -S OUTPUT 2>/dev/null | grep -q -- '-j ibx_adb_out$' && rc=1\n"));
        assertTrue(s.contains("ip6tables -w -S INPUT 2>/dev/null | grep -q -- '-j ibx_adb_in6$' && rc=1\n"));
        assertTrue(s.contains("[ $rc -eq 0 ] || echo ibx_remove_incomplete\nexit $rc\n"));
        assertTrue(s.endsWith("exit $rc\n"));
        // no blanket success
        assertFalse(s.contains("exit 0"));
        assertFalse(s.contains("restore"));
        for (String l : s.split("\n")) {
            if (l.trim().startsWith("iptables") || l.trim().startsWith("ip6tables")) {
                assertTrue(l, l.contains(" -w "));
            }
        }
    }

    @Test
    public void fingerprintChangesWithEveryParameterTheRulesDependOn() {
        FenceRules.Params base = params(FenceMode.ON, Arrays.asList(5555), new ArrayList<String>());
        String f = base.fingerprint();
        assertEquals(f, params(FenceMode.ON, Arrays.asList(5555), new ArrayList<String>()).fingerprint());
        assertFalse(f.equals(params(FenceMode.WATCH, Arrays.asList(5555), new ArrayList<String>()).fingerprint()));
        assertFalse(f.equals(params(FenceMode.ON, Arrays.asList(5556, 5555), new ArrayList<String>()).fingerprint()));
        assertFalse(f.equals(params(FenceMode.ON, Arrays.asList(5555), Arrays.asList("192.0.2.9")).fingerprint()));
        assertFalse(f.equals(new FenceRules.Params(FenceMode.ON, Arrays.asList(5555), 47155, 47156, 10123,
                "10.8.0.0/16", new ArrayList<String>()).fingerprint()));
        assertFalse(f.equals(new FenceRules.Params(FenceMode.ON, Arrays.asList(5555), 47155, 47156, 10124,
                "10.67.0.0/24", new ArrayList<String>()).fingerprint()));
        assertFalse(f.equals(new FenceRules.Params(FenceMode.ON, Arrays.asList(5555), 47157, 47156, 10123,
                "10.67.0.0/24", new ArrayList<String>()).fingerprint()));
        // the order of the ports does not matter, the log fallback is not a parameter
        assertEquals(params(FenceMode.ON, Arrays.asList(5556, 5555), new ArrayList<String>()).fingerprint(),
                params(FenceMode.ON, Arrays.asList(5555, 5556), new ArrayList<String>()).fingerprint());
        assertEquals(f, base.withoutLog().fingerprint());
    }

    @Test
    public void withoutLogKeepsEveryRefusalAndDropsOnlyTheLogLines() {
        FenceRules.Params w = params(FenceMode.WATCH, Arrays.asList(5555), Arrays.asList("192.0.2.9"));
        String v4 = FenceRules.restoreV4(w);
        String v4NoLog = FenceRules.restoreV4(w.withoutLog());
        assertTrue(v4.contains("-j LOG"));
        assertFalse(v4NoLog.contains("LOG"));
        assertFalse(v4NoLog.contains("limit"));
        assertEquals(count(v4, "-j REJECT"), count(v4NoLog, "-j REJECT"));
        assertEquals(count(v4, "-j RETURN"), count(v4NoLog, "-j RETURN"));
        assertFalse(FenceRules.restoreV6(w.withoutLog()).contains("LOG"));
        // on mode has no log lines to drop
        FenceRules.Params on = params(FenceMode.ON, Arrays.asList(5555), new ArrayList<String>());
        assertEquals(FenceRules.restoreV4(on), FenceRules.restoreV4(on.withoutLog()));
    }

    @Test
    public void paramsRefuseWhatCouldBreakTheScript() {
        refuse(FenceMode.OFF, Arrays.asList(5555), 47155, 47156, 10123, "10.67.0.0/24", "x");
        refuse(FenceMode.ON, new ArrayList<Integer>(), 47155, 47156, 10123, "10.67.0.0/24", "x");
        refuse(FenceMode.ON, Arrays.asList(5555), 5555, 47156, 10123, "10.67.0.0/24", "x");
        refuse(FenceMode.ON, Arrays.asList(5555), 47155, 47155, 10123, "10.67.0.0/24", "x");
        refuse(FenceMode.ON, Arrays.asList(5555), 47155, 47156, 0, "10.67.0.0/24", "x");
        refuse(FenceMode.ON, Arrays.asList(5555), 47155, 47156, 10123, "10.67.0.1/24", "x");
        refuse(FenceMode.ON, Arrays.asList(5555), 47155, 47156, 10123, "10.67.0.0/24; reboot", "x");
        refuse(FenceMode.ON, Arrays.asList(5555), 47155, 47156, 10123, "10.67.0.0/24", "1.2.3.4 -j ACCEPT");
        refuse(FenceMode.ON, Arrays.asList(70000), 47155, 47156, 10123, "10.67.0.0/24", "x");
    }

    private static void refuse(FenceMode mode, List<Integer> ports, int c1, int c2, int uid, String net, String deny) {
        try {
            new FenceRules.Params(mode, ports, c1, c2, uid, net,
                    "x".equals(deny) ? new ArrayList<String>() : Arrays.asList(deny));
            fail("accepted " + mode + " " + ports + " " + c1 + " " + c2 + " " + uid + " " + net + " " + deny);
        } catch (IllegalArgumentException expected) {
            // refused
        }
    }

    private static int count(String text, String part) {
        int n = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + 1)) {
            n++;
        }
        return n;
    }
}
