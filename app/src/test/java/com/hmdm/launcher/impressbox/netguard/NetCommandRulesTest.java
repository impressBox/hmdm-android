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

package com.hmdm.launcher.impressbox.netguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.command.StateFiles;
import com.hmdm.launcher.impressbox.netguard.NetworkGuard.Verdict;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class NetCommandRulesTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void offeredByLevelAndDeviceOwner() {
        assertEquals(Arrays.asList("wifiAdd", "setProxy"), NetCommandRules.offeredCommands(26, true));
        assertEquals(Arrays.asList("wifiAdd", "setProxy"), NetCommandRules.offeredCommands(28, true));
        assertEquals(Arrays.asList("wifiAdd", "setProxy", "setPrivateDns"), NetCommandRules.offeredCommands(29, true));
        assertEquals(Arrays.asList("wifiAdd", "setProxy", "setPrivateDns"), NetCommandRules.offeredCommands(34, true));
        assertTrue(NetCommandRules.offeredCommands(34, false).isEmpty());
        assertTrue(NetCommandRules.offeredCommands(25, true).isEmpty());
        assertFalse(NetCommandRules.offered("exec", 34, true));
    }

    @Test
    public void wpa3NeedsAndroid10() {
        assertEquals("wpa3-sae needs Android 10", NetCommandRules.wifiSecurityProblem("wpa3-sae", 28));
        assertNull(NetCommandRules.wifiSecurityProblem("wpa3-sae", 29));
        assertNull(NetCommandRules.wifiSecurityProblem("wpa2-psk", 26));
    }

    @Test
    public void pendingDeadlineCoversTheVerifyWindow() {
        assertEquals(1000 + 90 + 180, NetCommandRules.pendingDeadlineSeconds(1000, 0));
        assertEquals(1000 + 300 + 180, NetCommandRules.pendingDeadlineSeconds(1000, 9999));
        assertEquals(1000 + 30 + 180, NetCommandRules.pendingDeadlineSeconds(1000, 5));
    }

    private static NetworkGuard.Outcome outcome(Verdict v, String kind, String previous, boolean recovered) {
        return new NetworkGuard.Outcome(v, "c1", kind, previous, 4, 12000, "HMDM not reachable within 90 s", recovered);
    }

    @Test
    public void verdictsBecomeCodes() {
        assertEquals(CommandCode.OK, NetCommandRules.toResult(outcome(Verdict.KEPT, "setProxy", "{}", false)).code);
        assertEquals(CommandCode.ROLLED_BACK, NetCommandRules.toResult(outcome(Verdict.ROLLED_BACK, "setProxy", "{}", true)).code);
        assertEquals(CommandCode.FAILED, NetCommandRules.toResult(outcome(Verdict.APPLY_FAILED, "setProxy", "{}", false)).code);
        assertEquals(CommandCode.FAILED, NetCommandRules.toResult(outcome(Verdict.ROLLBACK_FAILED, "setProxy", "{}", true)).code);
        assertEquals(CommandCode.REFUSED, NetCommandRules.toResult(outcome(Verdict.BUSY, "setProxy", null, false)).code);
    }

    @Test
    public void recoveredRollbackSaysSo() {
        CommandResult r = NetCommandRules.toResult(outcome(Verdict.ROLLED_BACK, "setPrivateDns",
                NetState.dns("hostname", "dns.example"), true));
        assertEquals(CommandCode.ROLLED_BACK, r.code);
        assertTrue(r.message.startsWith("restored after a restart"));
        assertTrue(r.data.path("recovered").asBoolean());
        assertEquals("hostname", r.data.path("previousMode").asText());
        assertEquals("dns.example", r.data.path("previousHost").asText());
    }

    @Test
    public void wifiResultCarriesNetworkIdOnlyWhenKept() {
        String s = NetState.wifi("lab", 3, "home", 7);
        CommandResult kept = NetCommandRules.toResult(outcome(Verdict.KEPT, "wifiAdd", s, false));
        assertEquals(7, kept.data.path("networkId").asInt());
        assertEquals("home", kept.data.path("previousSsid").asText());
        CommandResult back = NetCommandRules.toResult(outcome(Verdict.ROLLED_BACK, "wifiAdd", s, false));
        assertFalse(back.data.has("networkId"));
        assertEquals("home", back.data.path("previousSsid").asText());
    }

    @Test
    public void proxyResultShowsThePreviousProxy() {
        CommandResult r = NetCommandRules.toResult(outcome(Verdict.KEPT, "setProxy",
                NetState.proxy("manual", "p.example", 3128, null, null), false));
        assertEquals("manual", r.data.path("previous").path("mode").asText());
        assertEquals("p.example", r.data.path("previous").path("host").asText());
        assertEquals(3128, r.data.path("previous").path("port").asInt());
    }

    // --- the passphrase never leaves: not in the record on disk, not in any event, not in the result ---

    private static final String SECRET = "hunter2-hunter2";

    @Test
    public void passphraseIsNotInRecordEventsOrResult() throws Exception {
        final File file = new File(tmp.getRoot(), "netguard/pending.json");
        final List<String> events = new ArrayList<>();
        final List<String> records = new ArrayList<>();
        NetworkGuard.Device dev = new NetworkGuard.Device() {
            long t = 1_800_000_000_000L;

            @Override
            public void restore(String kind, String previous) {
            }

            @Override
            public boolean hmdmReachable() {
                String text = StateFiles.read(file);
                if (text != null) {
                    records.add(text);
                }
                t += 1000;
                return false;
            }

            @Override
            public BootSnapshot boot() {
                return new BootSnapshot(5, t, t, null);
            }

            @Override
            public long nowMs() {
                return t;
            }

            @Override
            public long elapsedMs() {
                return t;
            }

            @Override
            public void sleep(long ms) {
                t += ms;
            }
        };
        NetworkGuard.Events ev = new NetworkGuard.Events() {
            @Override
            public void emit(String type, String severity, String message, Map<String, Object> payload) {
                events.add(type + "|" + message + "|" + payload);
            }
        };
        NetworkGuard guard = new NetworkGuard(new GuardStore(file), dev, ev);
        NetworkGuard.Outcome o = guard.run("c9", new NetworkGuard.Change() {
            // the change holds the secret, as the Android glue does; the guard never sees it
            private final String passphrase = SECRET;

            @Override
            public String kind() {
                return "wifiAdd";
            }

            @Override
            public String capture() {
                return NetState.wifi("lab", 3, "home", -1);
            }

            @Override
            public String apply() {
                return NetState.wifi("lab", 3, "home", passphrase.length());
            }
        }, 30);
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertFalse(events.isEmpty());
        assertFalse(records.isEmpty());
        for (String e : events) {
            assertFalse(e, e.contains(SECRET));
        }
        for (String r : records) {
            assertFalse(r, r.contains(SECRET));
        }
        assertFalse(NetCommandRules.toResult(o).data.toString().contains(SECRET));
        assertFalse(NetCommandRules.toResult(o).message.contains(SECRET));
    }

    // --- review-1b C1: Wi-Fi list visibility ---------------------------------------------------------------

    @Test
    public void wifiAddNeedsAVisibleConfiguredList() {
        assertNull(NetCommandRules.wifiListProblem(30, true, true, 3));
        assertNull(NetCommandRules.wifiListProblem(30, true, false, 0)); // not connected, nothing configured: fine
        assertTrue(NetCommandRules.wifiListProblem(30, false, true, 3) != null); // location off or not permitted
        assertTrue(NetCommandRules.wifiListProblem(29, false, false, 0) != null);
        assertTrue(NetCommandRules.wifiListProblem(30, true, true, 0) != null); // connected but the list is hidden
        assertNull(NetCommandRules.wifiListProblem(28, false, false, 2)); // before Android 10 location does not matter
        assertTrue(NetCommandRules.wifiListProblem(28, false, true, 0) != null);
    }

    @Test
    public void anEmptyWifiListIsTrustedOnlyWhenItCanBeSeen() {
        assertTrue(NetCommandRules.emptyWifiListTrusted(30, true, true));
        assertFalse(NetCommandRules.emptyWifiListTrusted(30, true, false));
        assertFalse(NetCommandRules.emptyWifiListTrusted(30, false, true));
        assertTrue(NetCommandRules.emptyWifiListTrusted(27, true, false));
    }

    // --- review-1b H1: private DNS off needs L1 also to roll back ------------------------------------------

    @Test
    public void privateDnsNeedsL1WhenTheNewOrTheCurrentModeIsOff() {
        String off = NetState.dns("off", null);
        String opp = NetState.dns("opportunistic", null);
        String host = NetState.dns("hostname", "dns.example");
        assertTrue(NetCommandRules.dnsNeedsL1(opp, "off"));
        assertTrue(NetCommandRules.dnsNeedsL1(off, "hostname"));
        assertTrue(NetCommandRules.dnsNeedsL1(off, "opportunistic"));
        assertFalse(NetCommandRules.dnsNeedsL1(opp, "hostname"));
        assertFalse(NetCommandRules.dnsNeedsL1(host, "opportunistic"));
    }

    // --- review-1b L10: proxy arguments ---------------------------------------------------------------------

    @Test
    public void proxyArgumentsAreChecked() {
        List<String> none = new ArrayList<>();
        assertNull(NetCommandRules.proxyProblem("manual", "proxy.example", 3128, none, null));
        assertNull(NetCommandRules.proxyProblem("manual", "10.1.2.3", 8080,
                Arrays.asList("localhost", "*.example.com", ".example.org", "10.0.0.1"), null));
        assertNull(NetCommandRules.proxyProblem("none", null, 0, null, null));
        assertNull(NetCommandRules.proxyProblem("pac", null, 0, null, "https://cfg.example/p.pac"));
        for (String bad : new String[] {"", "bad host", "proxy.example:3128", "-x.example", "x..example", "x_y.example",
                "http://proxy.example", "[::1]", "proxy.example/"}) {
            assertTrue(bad, NetCommandRules.proxyProblem("manual", bad, 3128, none, null) != null);
        }
        assertTrue(NetCommandRules.proxyProblem("manual", "p.example", 0, none, null) != null);
        assertTrue(NetCommandRules.proxyProblem("manual", "p.example", 70000, none, null) != null);
        for (String bad : new String[] {"", "a b", "a,b", "exa mple.com", "**.example", "a/b", "*"}) {
            assertTrue(bad, NetCommandRules.proxyProblem("manual", "p.example", 3128, Arrays.asList(bad), null) != null);
        }
        assertTrue(NetCommandRules.proxyProblem("pac", null, 0, null, "ftp://x/p.pac") != null);
        assertTrue(NetCommandRules.proxyProblem("pac", null, 0, null, "http://x/a b.pac") != null);
        assertTrue(NetCommandRules.proxyProblem("pac", null, 0, null, null) != null);
    }
}
