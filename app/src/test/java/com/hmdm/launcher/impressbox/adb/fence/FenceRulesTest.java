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

    @Test
    public void applyScriptHasTheRestoresThenTheJumpsEachOnlyIfMissing() {
        String s = FenceRules.applyScript(params(FenceMode.ON, Arrays.asList(5555), new ArrayList<String>()));
        assertTrue(s.startsWith("set -e\niptables-restore -w --noflush <<'IBX_FENCE_V4_EOF'\n*filter\n"));
        assertTrue(s.contains("IBX_FENCE_V4_EOF\nip6tables-restore -w --noflush <<'IBX_FENCE_V6_EOF'\n*filter\n"));
        String jumps = s.substring(s.indexOf("IBX_FENCE_V6_EOF\niptables"));
        assertEquals(lines(
                "IBX_FENCE_V6_EOF",
                "iptables -w -C INPUT -p tcp -m multiport --dports 5555,47155 -j ibx_adb_in 2>/dev/null || "
                        + "iptables -w -I INPUT 1 -p tcp -m multiport --dports 5555,47155 -j ibx_adb_in",
                "iptables -w -C OUTPUT -o lo -p tcp -m multiport --dports 5555,47156 -j ibx_adb_out 2>/dev/null || "
                        + "iptables -w -I OUTPUT 1 -o lo -p tcp -m multiport --dports 5555,47156 -j ibx_adb_out",
                "ip6tables -w -C INPUT -p tcp -m multiport --dports 5555,47155 -j ibx_adb_in6 2>/dev/null || "
                        + "ip6tables -w -I INPUT 1 -p tcp -m multiport --dports 5555,47155 -j ibx_adb_in6"), jumps);
        // every call that talks to the packet filter waits for the lock
        for (String l : s.split("\n")) {
            if (l.startsWith("iptables") || l.startsWith("ip6tables")) {
                assertTrue(l, l.contains(" -w "));
            }
        }
    }

    @Test
    public void extraAdbdPortsGoIntoEveryJump() {
        String s = FenceRules.applyScript(params(FenceMode.ON, Arrays.asList(5556, 5555), new ArrayList<String>()));
        assertTrue(s.contains("-m multiport --dports 5556,5555,47155 -j ibx_adb_in\n"));
        assertTrue(s.contains("-m multiport --dports 5556,5555,47156 -j ibx_adb_out\n"));
        assertTrue(s.contains("-m multiport --dports 5556,5555,47155 -j ibx_adb_in6"));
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
    public void removeScriptRemovesJumpsThenChainsAndNeverFails() {
        String s = FenceRules.removeScript();
        for (String chain : new String[]{"ibx_adb_in", "ibx_adb_out", "ibx_adb_in6"}) {
            assertTrue(chain, s.contains("-F " + chain + " 2>/dev/null || true"));
            assertTrue(chain, s.contains("-X " + chain + " 2>/dev/null || true"));
            assertTrue(chain, s.indexOf("-j " + chain + "$' | head") < s.indexOf("-F " + chain));
        }
        assertTrue(s.endsWith("exit 0\n"));
        assertFalse(s.contains("restore"));
        for (String l : s.split("\n")) {
            if (l.trim().startsWith("iptables") || l.trim().startsWith("ip6tables")) {
                assertTrue(l, l.contains(" -w "));
            }
        }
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
