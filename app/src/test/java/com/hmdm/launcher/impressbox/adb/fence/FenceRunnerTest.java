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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class FenceRunnerTest {

    private static final long MIN = 60_000L;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** Scripted canaries; counts how often the sockets would have been used. */
    private static final class FakeCanaries extends CanaryListeners {
        Canaries answer = new Canaries(CanaryResult.ACCEPTED, CanaryResult.ACCEPTED, CanaryResult.ACCEPTED);
        int checks;
        boolean open;
        int closes;

        FakeCanaries() {
            super(47155, 47156);
        }

        @Override
        public Canaries check() {
            checks++;
            open = true;
            return answer;
        }

        @Override
        public boolean listening() {
            return open;
        }

        @Override
        public void close() {
            open = false;
            closes++;
        }
    }

    private class FakeHost implements FenceRunner.Host {
        FenceSettings settings = FenceSettings.defaults();
        long now = 1000;
        long bootId = 1;
        String[] tables = new String[0];
        final List<String> commands = new ArrayList<>();
        final List<FenceState> reports = new ArrayList<>();
        final List<Map<String, Object>> payloads = new ArrayList<>();
        int runnerRequests;
        int envCalls;
        ShellRunner.Result result = new ShellRunner.Result(0, "", false);
        /** When set, answers a command line instead of {@link #result}. */
        java.util.function.Function<String, ShellRunner.Result> responder;
        /** A good apply makes the canaries refuse and a good remove makes them accept, like the real rules do. */
        boolean flip = true;
        List<Integer> ports = Arrays.asList(5555);
        int canaryIn = 47155;
        int uid = 10123;
        /** What the state file said about "may be loaded" at the moment each root command started. */
        final List<Boolean> flagAtRun = new ArrayList<>();

        @Override
        public FenceSettings settings() {
            return settings;
        }

        @Override
        public FenceController.Env env() {
            envCalls++;
            return new FenceController.Env(ports, canaryIn, 47156, uid);
        }

        @Override
        public long bootId() {
            return bootId;
        }

        @Override
        public long msSinceBoot() {
            return now;
        }

        @Override
        public long nowMs() {
            return now;
        }

        @Override
        public String[] procNetTables() {
            return tables;
        }

        @Override
        public ShellRunner shellRunner() {
            runnerRequests++;
            return (line, timeout) -> {
                commands.add(line);
                order.add("command");
                flagAtRun.add(new FenceStore(stateFile).load().rulesApplied);
                ShellRunner.Result r = responder != null ? responder.apply(line) : result;
                if (flip && r.exit == 0) {
                    canaries.answer = line.contains("restore") ? Canaries.allRefused()
                            : new Canaries(CanaryResult.ACCEPTED, CanaryResult.ACCEPTED, CanaryResult.ACCEPTED);
                }
                return r;
            };
        }

        int freshCalls;
        /** The order of "fresh" and "command" calls, to show the fresh look comes first. */
        final List<String> order = new ArrayList<>();
        CanaryResult connectResult = CanaryResult.UNKNOWN;
        final List<Integer> connects = new ArrayList<>();

        @Override
        public void freshLocalAdb() {
            freshCalls++;
            order.add("fresh");
        }

        @Override
        public CanaryResult connectLocal(int port) {
            connects.add(port);
            return connectResult;
        }

        @Override
        public void report(FenceState state, Map<String, Object> payload) {
            reports.add(state);
            payloads.add(payload);
        }
    }

    private FakeHost host;
    private FakeCanaries canaries;
    private FenceStore store;
    private FenceRunner runner;
    private File stateFile;

    @Before
    public void setUp() {
        host = new FakeHost();
        canaries = new FakeCanaries();
        stateFile = new File(tmp.getRoot(), "fence.txt");
        store = new FenceStore(stateFile);
        runner = new FenceRunner(host, store, canaries);
    }

    private void runAll(FenceRunner r, int times) {
        for (int i = 0; i < times; i++) {
            host.now += MIN;
            r.run(FenceRunner.Trigger.TICK);
        }
    }

    @Test
    public void defaultOffTouchesNothingAtAnyTrigger() {
        store.markProvisioned();
        for (FenceRunner.Trigger t : FenceRunner.Trigger.values()) {
            host.now += MIN;
            runner.run(t);
        }
        assertEquals(0, canaries.checks);
        assertFalse(canaries.listening());
        assertEquals(0, host.runnerRequests);
        assertTrue(host.commands.isEmpty());
        assertTrue(host.reports.isEmpty());
        assertNull(runner.snapshot());
        assertFalse(store.load().rulesApplied);
    }

    @Test
    public void offWithAnSuRouteSetStillTouchesNothing() {
        host.settings = FenceSettings.parse(null, "su", null, null);
        store.markProvisioned();
        runAll(runner, 5);
        assertEquals(0, canaries.checks);
        assertEquals(0, host.runnerRequests);
        assertTrue(host.reports.isEmpty());
    }

    @Test
    public void openCanarySocketsAreClosedWhenTheModeGoesOff() {
        host.settings = FenceSettings.parse("watch", "su", null, null);
        store.markProvisioned();
        runAll(runner, 1);
        assertTrue(canaries.listening());
        host.settings = FenceSettings.parse("off", "su", null, null);
        runAll(runner, 1);
        assertFalse(canaries.listening());
        assertEquals(1, canaries.closes);
    }

    @Test
    public void notProvisionedMeansNoSocketsAndNoRoot() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        runAll(runner, 4);
        assertEquals(0, canaries.checks);
        assertFalse(canaries.listening());
        assertEquals(0, host.runnerRequests);
        assertTrue(host.commands.isEmpty());
        assertEquals(1, host.reports.size());
        assertEquals(FenceState.OFF, host.reports.get(0));
        assertEquals("not_provisioned", host.payloads.get(0).get("reason"));
    }

    @Test
    public void theFlagStartsTheFence() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        runAll(runner, 1);
        assertTrue(host.commands.isEmpty());
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(1, host.commands.size());
        assertTrue(host.commands.get(0).startsWith("su -c '"));
        // one read before the apply and one right after it
        assertEquals(2, canaries.checks);
    }

    @Test
    public void aTickWithEveryCanaryRefusedRunsNoRoot() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        store.markProvisioned();
        runAll(runner, 1); // boot: canaries show nothing loaded, rules go in
        assertEquals(1, host.commands.size());
        canaries.answer = Canaries.allRefused();
        runAll(runner, 30);
        assertEquals(1, host.commands.size());
        assertEquals(1, host.runnerRequests);
        assertEquals(FenceState.APPLIED, runner.machine().state());
        Map<String, Object> snap = runner.snapshot();
        assertNotNull(snap);
        assertEquals("applied", snap.get("state"));
    }

    @Test
    public void aLostHalfIsAppliedAgainOnlyAfterTheRetryPause() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        store.markProvisioned();
        runAll(runner, 1);
        canaries.answer = Canaries.allRefused();
        runAll(runner, 3);
        canaries.answer = new Canaries(CanaryResult.REFUSED, CanaryResult.ACCEPTED, CanaryResult.REFUSED);
        runAll(runner, 1);
        // just after the successful apply, a missing half is not hammered
        assertEquals(1, host.commands.size());
        runAll(runner, 5);
        assertEquals(2, host.commands.size());
    }

    @Test
    public void watchModeLoadsRulesAndReportsWatching() {
        host.settings = FenceSettings.parse("watch", "su", null, null);
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(FenceState.WATCHING, runner.machine().state());
        assertEquals(1, host.commands.size());
    }

    @Test
    public void noRouteMeansNoRootAndAHardFailureReport() {
        host.settings = FenceSettings.parse("on", null, null, null);
        store.markProvisioned();
        runAll(runner, 3);
        assertEquals(0, host.runnerRequests);
        assertEquals(FenceState.FAILED, runner.machine().state());
        assertEquals(1, host.reports.size());
        assertEquals("no_root_route", host.payloads.get(0).get("reason"));
        assertEquals(1, store.load().hardFailureBoots);
    }

    @Test
    public void rulesLoadedSurviveARestartAndOffRemovesThem() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        store.markProvisioned();
        runAll(runner, 1);
        assertTrue(store.load().rulesApplied);

        // the launcher process restarts, the configuration now says off
        FenceRunner again = new FenceRunner(host, new FenceStore(stateFile), canaries);
        host.settings = FenceSettings.parse("off", "su", null, null);
        runAll(again, 1);
        assertEquals(2, host.commands.size());
        assertTrue(host.commands.get(1).contains("ibx_adb"));
        assertFalse(store.load().rulesApplied);
        assertEquals(FenceState.OFF, again.machine().state());
        // and then it is quiet again
        int before = host.commands.size();
        runAll(again, 5);
        assertEquals(before, host.commands.size());
    }

    @Test
    public void aForeignSessionDefersTheAdbdRootRouteWithoutRoot() {
        host.settings = FenceSettings.parse("on", "adbd_root", null, null);
        store.markProvisioned();
        host.tables = new String[]{
                "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
                        + "   0: 0A02000C:15B3 070200C0:D431 01 00000000:00000000 00:00000000 00000000 2000 0 1 1 0\n"};
        runAll(runner, 2);
        assertEquals(FenceState.MISSING_DEFERRED, runner.machine().state());
        assertEquals(0, host.runnerRequests);
    }

    @Test
    public void theProcTablesAreReadOnlyWhileTheFenceIsOn() {
        final int[] reads = {0};
        FakeHost h = new FakeHost() {
            @Override
            public String[] procNetTables() {
                reads[0]++;
                return super.procNetTables();
            }
        };
        store.markProvisioned();
        new FenceRunner(h, store, canaries).run(FenceRunner.Trigger.BOOT);
        assertEquals(0, reads[0]);
        assertEquals(0, h.envCalls);
        h.settings = FenceSettings.parse("on", "su", null, null);
        new FenceRunner(h, store, canaries).run(FenceRunner.Trigger.BOOT);
        assertEquals(1, reads[0]);
    }

    @Test
    public void aThrowingHostNeverEscapes() {
        FakeHost bad = new FakeHost() {
            @Override
            public FenceSettings settings() {
                throw new IllegalStateException("not ready");
            }
        };
        assertNull(new FenceRunner(bad, store, canaries).run(FenceRunner.Trigger.START));
    }

    // ---- the review fixes (R4.3a3)

    private static String listenLine(int port, int uid) {
        return "   0: 00000000:" + String.format("%04X", port) + " 00000000:0000 0A 00000000:00000000 00:00000000 "
                + "00000000 " + uid + "        0 1 1 0000000000000000 100 0 0 10 0\n";
    }

    private static final String TABLE_HEADER =
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n";

    private void startOn(String firewall) {
        host.settings = FenceSettings.parse(firewall, "su", null, null);
        store.markProvisioned();
        runAll(runner, 1);
    }

    @Test
    public void watchToOnIsAppliedAlthoughEveryCanaryRefuses() {
        startOn("watch");
        runAll(runner, 3);
        assertEquals(1, host.commands.size());
        host.settings = FenceSettings.parse("on", "su", null, null);
        runAll(runner, 1);
        assertEquals(2, host.commands.size());
        assertTrue(host.commands.get(1).contains("-j DROP"));
        assertFalse(host.commands.get(1).contains("LOG"));
        assertEquals(FenceState.REAPPLIED, runner.machine().state());
        // and then it is quiet again
        runAll(runner, 5);
        assertEquals(2, host.commands.size());
    }

    @Test
    public void onToWatchIsAppliedToo() {
        startOn("on");
        host.settings = FenceSettings.parse("watch", "su", null, null);
        runAll(runner, 1);
        assertEquals(2, host.commands.size());
        assertTrue(host.commands.get(1).contains("LOG"));
        assertFalse(host.commands.get(1).contains("-j DROP"));
        assertEquals(FenceState.WATCHING, runner.machine().state());
    }

    @Test
    public void aCorrectedVpnNetIsAppliedAlthoughEveryCanaryRefuses() {
        host.settings = FenceSettings.parse("on", "su", "10.99.0.0/24", null);
        store.markProvisioned();
        runAll(runner, 2);
        host.settings = FenceSettings.parse("on", "su", "10.67.0.0/24", null);
        runAll(runner, 1);
        assertEquals(2, host.commands.size());
        assertTrue(host.commands.get(0).contains("-s 10.99.0.0/24"));
        assertTrue(host.commands.get(1).contains("-s 10.67.0.0/24"));
        assertFalse(host.commands.get(1).contains("10.99.0.0/24"));
    }

    @Test
    public void aChangedDenyListAndAChangedUidAreAppliedToo() {
        startOn("on");
        host.settings = FenceSettings.parse("on", "su", null, "192.0.2.9");
        runAll(runner, 1);
        assertEquals(2, host.commands.size());
        host.uid = 10124;
        runAll(runner, 1);
        assertEquals(3, host.commands.size());
        assertTrue(host.commands.get(2).contains("--uid-owner 10124"));
    }

    @Test
    public void aChangedPortDeletesTheOldJumpAndAddsTheNewOneInOneScript() {
        startOn("on");
        host.ports = Arrays.asList(5556, 5555);
        runAll(runner, 1);
        assertEquals(2, host.commands.size());
        String script = host.commands.get(1);
        assertTrue(script.contains("--dports 5556,5555,47155 -j ibx_adb_in"));
        assertTrue(script.indexOf("-j ibx_adb_in$' | head") < script.indexOf("-I INPUT 1"));
    }

    @Test
    public void theFlagIsOnDiskBeforeRootRuns() {
        startOn("on");
        assertEquals(1, host.flagAtRun.size());
        assertTrue(host.flagAtRun.get(0));
    }

    @Test
    public void aLauncherKilledMidApplyStillRemovesWhenTheModeGoesOff() {
        host.result = new ShellRunner.Result(1, "something broke", false);
        startOn("on"); // soft failure: the rules may be half loaded, the flag says so
        assertTrue(store.load().rulesApplied);
        FenceRunner again = new FenceRunner(host, new FenceStore(stateFile), canaries);
        host.settings = FenceSettings.parse("off", "su", null, null);
        host.result = new ShellRunner.Result(0, "", false);
        runAll(again, 1);
        assertEquals(2, host.commands.size());
        assertTrue(host.commands.get(1).contains("ibx_remove") || host.commands.get(1).contains("-F ibx_adb_in"));
        assertFalse(store.load().rulesApplied);
    }

    @Test
    public void aRemoveThatLeftRulesBehindIsReportedAndKeepsTheFlag() {
        startOn("on");
        host.responder = line -> line.contains("restore") ? new ShellRunner.Result(0, "", false)
                : new ShellRunner.Result(1, "ibx_remove_incomplete\n", false);
        host.settings = FenceSettings.parse("off", "su", null, null);
        runAll(runner, 1);
        assertEquals(FenceState.FAILED, runner.machine().state());
        assertEquals("remove_failed", runner.machine().reason());
        assertEquals("soft", runner.machine().failure());
        assertEquals("remove_failed", host.payloads.get(host.payloads.size() - 1).get("reason"));
        assertTrue(store.load().rulesApplied);
        // retried after the pause, and a good remove then clears it
        host.responder = null;
        runAll(runner, 5);
        assertFalse(store.load().rulesApplied);
        assertEquals(FenceState.OFF, runner.machine().state());
    }

    @Test
    public void aNewBootClearsTheFlagWithoutRootAndOffWithNoRouteIsQuiet() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        store.markProvisioned();
        runAll(runner, 1);
        assertTrue(store.load().rulesApplied);
        // reboot: the rules are gone, and the setting is off with no route to remove anything
        host.bootId = 2;
        host.settings = FenceSettings.parse("off", "none", null, null);
        int before = host.commands.size();
        FenceMachine.Decision d = runner.run(FenceRunner.Trigger.BOOT);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertEquals(FenceState.OFF, d.state);
        assertEquals(before, host.commands.size());
        assertFalse(store.load().rulesApplied);
        assertEquals(0, runner.machine().hardFailureBoots());
        host.bootId = 3;
        assertEquals(FenceState.OFF, runner.run(FenceRunner.Trigger.BOOT).state);
        assertEquals(0, runner.machine().hardFailureBoots());
    }

    @Test
    public void aChangeOfRouteClearsTheHardFailureBlock() {
        host.settings = FenceSettings.parse("on", "none", null, null);
        store.markProvisioned();
        runAll(runner, 2);
        assertEquals("no_root_route", runner.machine().reason());
        assertEquals(1, runner.machine().hardFailureBoots());
        host.settings = FenceSettings.parse("on", "su", null, null);
        runAll(runner, 1);
        assertEquals(1, host.commands.size());
        assertEquals(FenceState.APPLIED, runner.machine().state());
        assertEquals(0, runner.machine().hardFailureBoots());
    }

    @Test
    public void aChangeOfModeClearsAHardFailureOfTheOldMode() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.result = new ShellRunner.Result(1, "iptables: No chain/target/match by that name.", false);
        store.markProvisioned();
        runAll(runner, 3);
        assertEquals(1, host.commands.size());
        assertEquals("hard", runner.machine().failure());
        host.settings = FenceSettings.parse("watch", "su", null, null);
        host.result = new ShellRunner.Result(0, "", false);
        runAll(runner, 1);
        assertEquals(2, host.commands.size());
        assertEquals(FenceState.WATCHING, runner.machine().state());
    }

    @Test
    public void aSessionRunIgnoresTheRetryPauseAfterAdbdAway() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.result = new ShellRunner.Result(255, "local adb: UNREACHABLE", false);
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals("adbd_away", runner.machine().reason());
        assertEquals("soft", runner.machine().failure());
        runAll(runner, 2);
        assertEquals(1, host.commands.size());
        // the session opened adbd: now it can work
        host.result = new ShellRunner.Result(0, "", false);
        host.now += 1000;
        runner.run(FenceRunner.Trigger.SESSION);
        assertEquals(2, host.commands.size());
        assertEquals(FenceState.APPLIED, runner.machine().state());
    }

    @Test
    public void otherSoftFailuresStillWaitForTheirPauseOnASessionRun() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.result = new ShellRunner.Result(4, "Another app is currently holding the xtables lock", false);
        store.markProvisioned();
        runAll(runner, 1);
        host.now += 1000;
        runner.run(FenceRunner.Trigger.SESSION);
        assertEquals(1, host.commands.size());
    }

    @Test
    public void thePostApplyCanariesAreTheOnesReported() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(1, host.reports.size());
        assertEquals(FenceState.APPLIED, host.reports.get(0));
        @SuppressWarnings("unchecked")
        Map<String, Object> c = (Map<String, Object>) host.payloads.get(0).get("canaries");
        assertEquals("refused", c.get("v4in"));
        assertEquals("refused", c.get("v4out"));
        assertEquals("refused", c.get("v6in"));
        // one read before the apply, one right after it
        assertEquals(2, canaries.checks);
    }

    @Test
    public void anApplyThatLeavesACanaryAcceptedIsReportedAsThatNotAsApplied() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.flip = false;
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(1, host.reports.size());
        assertEquals(FenceState.FAILED, host.reports.get(0));
        assertEquals("canary_missing_after_apply", host.payloads.get(0).get("reason"));
        @SuppressWarnings("unchecked")
        Map<String, Object> c = (Map<String, Object>) host.payloads.get(0).get("canaries");
        assertEquals("accepted", c.get("v4in"));
    }

    @Test
    public void threeAppliesThatLeaveACanaryAcceptedEndInAHardFailureForTheBoot() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.flip = false;
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(1, host.commands.size());
        runAll(runner, 5);
        assertEquals(2, host.commands.size());
        assertEquals("soft", runner.machine().failure());
        runAll(runner, 5);
        assertEquals(3, host.commands.size());
        assertEquals("hard", runner.machine().failure());
        assertEquals("canary_missing_after_apply", runner.machine().reason());
        runAll(runner, 60);
        assertEquals(3, host.commands.size());
        // the next boot tries again
        host.bootId = 2;
        runAll(runner, 1);
        assertEquals(4, host.commands.size());
    }

    @Test
    public void adbdOnAnUncoveredPortMeansNotFencedAndNoRootLoop() {
        startOn("on");
        runAll(runner, 1);
        assertTrue(runner.machine().fenced());
        host.tables = new String[]{TABLE_HEADER + listenLine(5556, 2000), ""};
        runAll(runner, 4);
        assertFalse(runner.machine().fenced());
        assertEquals(FenceState.FAILED, runner.machine().state());
        assertEquals("uncovered_port", runner.machine().reason());
        assertEquals("uncovered_port", host.payloads.get(host.payloads.size() - 1).get("reason"));
        assertEquals(1, host.commands.size());
        // the port is now known (a property names it): the jumps cover it and the fence is whole again
        host.ports = Arrays.asList(5556, 5555);
        runAll(runner, 1);
        assertEquals(2, host.commands.size());
        assertEquals(FenceState.REAPPLIED, runner.machine().state());
        runAll(runner, 1);
        assertTrue(runner.machine().fenced());
        assertEquals(2, host.commands.size());
    }

    @Test
    public void aListenerOfAnotherUserOrOnLoopbackOnlyIsNotAdbd() {
        startOn("on");
        host.tables = new String[]{TABLE_HEADER + listenLine(8080, 10123)
                + "   1: 0100007F:2328 00000000:0000 0A 00000000:00000000 00:00000000 00000000 2000 0 1 1 0\n", ""};
        runAll(runner, 2);
        assertTrue(runner.machine().fenced());
        assertEquals(FenceState.APPLIED, runner.machine().state());
    }

    @Test
    public void aRefusedLocalClientOnAFencedBoxIsLocalLockedOut() {
        startOn("on");
        // a reinstall gave the launcher a new uid: the old chain refuses the new local client, adbd listens
        host.uid = 10124;
        host.tables = new String[]{TABLE_HEADER + listenLine(5555, 2000), ""};
        host.connectResult = CanaryResult.REFUSED;
        host.responder = line -> new ShellRunner.Result(255, "local adb: UNREACHABLE", false);
        runAll(runner, 1);
        assertEquals(FenceState.FAILED, runner.machine().state());
        assertEquals("local_locked_out", runner.machine().reason());
        assertEquals(Arrays.asList(5555), host.connects);
        assertEquals("hard", runner.machine().failure());
        assertEquals("local_locked_out", host.payloads.get(host.payloads.size() - 1).get("reason"));
        int n = host.commands.size();
        runAll(runner, 30);
        assertEquals(n, host.commands.size());
    }

    @Test
    public void withoutAnyAdbdSignInTheTablesTheSameFailureIsOnlyAdbdAway() {
        startOn("on");
        host.uid = 10124;
        host.responder = line -> new ShellRunner.Result(255, "local adb: UNREACHABLE", false);
        runAll(runner, 1);
        assertEquals("adbd_away", runner.machine().reason());
        assertEquals("soft", runner.machine().failure());
    }

    @Test
    public void anUnknownFirewallValueKeepsTheAppliedRulesAndSaysBadSetting() {
        startOn("on");
        int before = host.commands.size();
        host.settings = FenceSettings.parse("observe", "su", null, null);
        runAll(runner, 1);
        assertEquals(before, host.commands.size());
        assertEquals(FenceState.APPLIED, runner.machine().state());
        assertEquals("bad_setting", runner.machine().reason());
        assertEquals("bad_setting", host.payloads.get(host.payloads.size() - 1).get("reason"));
        assertEquals("on", host.payloads.get(host.payloads.size() - 1).get("mode"));
        assertTrue(store.load().rulesApplied);
        runAll(runner, 5);
        assertEquals(before, host.commands.size());
        // the typo is fixed: the reason goes away, still no root
        host.settings = FenceSettings.parse("on", "su", null, null);
        runAll(runner, 1);
        assertEquals(before, host.commands.size());
        assertEquals(null, runner.machine().reason());
        // only a real off removes
        host.settings = FenceSettings.parse("off", "su", null, null);
        runAll(runner, 1);
        assertEquals(before + 1, host.commands.size());
    }

    @Test
    public void anUnknownFirewallValueWithNothingLoadedTouchesNothing() {
        host.settings = FenceSettings.parse("observe", "su", null, null);
        store.markProvisioned();
        runAll(runner, 3);
        assertEquals(0, canaries.checks);
        assertEquals(0, host.runnerRequests);
        assertEquals(0, host.envCalls);
        assertTrue(host.commands.isEmpty());
        assertEquals(1, host.reports.size());
        assertEquals("bad_setting", host.payloads.get(0).get("reason"));
    }

    @Test
    public void watchRetriesOnceWithoutTheLogRulesAndDoesNotCountAHardFailure() {
        host.settings = FenceSettings.parse("watch", "su", null, null);
        host.responder = line -> line.contains("LOG")
                ? new ShellRunner.Result(1, "iptables: No chain/target/match by that name.", false)
                : new ShellRunner.Result(0, "", false);
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(2, host.commands.size());
        assertTrue(host.commands.get(0).contains("LOG"));
        assertFalse(host.commands.get(1).contains("LOG"));
        assertEquals(FenceState.WATCHING, runner.machine().state());
        assertEquals(0, runner.machine().hardFailureBoots());
        assertTrue(runner.machine().fencePossible());
        assertEquals(1, host.reports.size());
        // later ticks cost no root and the rules are not re-applied with the log lines
        runAll(runner, 10);
        assertEquals(2, host.commands.size());
    }

    @Test
    public void watchWithoutLogThatStillFailsIsAHardFailure() {
        host.settings = FenceSettings.parse("watch", "su", null, null);
        host.result = new ShellRunner.Result(1, "iptables: No chain/target/match by that name.", false);
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(2, host.commands.size());
        assertEquals("hard", runner.machine().failure());
        assertEquals(1, runner.machine().hardFailureBoots());
    }

    @Test
    public void onModeDoesNotRetryWithoutLog() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.result = new ShellRunner.Result(1, "iptables: No chain/target/match by that name.", false);
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(1, host.commands.size());
        assertEquals("hard", runner.machine().failure());
    }

    @Test
    public void anIpv6FailureLeavesV4InPlaceAndIsReportedAsV6Failed() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.result = new ShellRunner.Result(1, "ibx_v4_done\nip6tables-restore: no table filter", false);
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(FenceState.FAILED, runner.machine().state());
        assertEquals("v6_failed", runner.machine().reason());
        assertEquals("hard", runner.machine().failure());
        // the v4 half may be loaded: off removes it
        assertTrue(store.load().rulesApplied);
    }

    @Test
    public void aPortClashIsReportedNotSwallowed() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.ports = Arrays.asList(47155);
        store.markProvisioned();
        runAll(runner, 2);
        assertEquals(0, host.commands.size());
        assertEquals("port_conflict", runner.machine().reason());
        assertEquals("port_conflict", host.payloads.get(0).get("reason"));
    }

    @Test
    public void modeOffAsksTheHostForNothing() {
        store.markProvisioned();
        runAll(runner, 5);
        assertEquals(0, host.envCalls);
    }

    // ---- R4.3a4

    @Test
    public void aSessionRunLooksAtTheLocalAdbClientAfreshBeforeRoot() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        store.markProvisioned();
        host.now += MIN;
        runner.run(FenceRunner.Trigger.SESSION);
        assertEquals(1, host.freshCalls);
        assertEquals(Arrays.asList("fresh", "command"), host.order);
    }

    @Test
    public void otherTriggersDoNotForceAFreshLocalAdbLook() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(0, host.freshCalls);
        assertEquals(1, host.commands.size());
    }

    @Test
    public void aSessionRunThatFoundNoAdbdIsTriedAgainAtTheNextTickNotInFiveMinutes() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.result = new ShellRunner.Result(255, "local adb: UNREACHABLE", false);
        store.markProvisioned();
        host.now += MIN;
        runner.run(FenceRunner.Trigger.SESSION);
        assertEquals("adbd_away", runner.machine().reason());
        assertEquals(1, host.commands.size());
        host.result = new ShellRunner.Result(0, "", false);
        host.now += 30_000;
        runner.run(FenceRunner.Trigger.TICK);
        assertEquals(1, host.commands.size());
        host.now += 30_000;
        runner.run(FenceRunner.Trigger.TICK);
        assertEquals(2, host.commands.size());
        assertEquals(FenceState.APPLIED, runner.machine().state());
    }

    @Test
    public void adbdAwayStaysSoftWhenTheFreshConnectIsNotRefused() {
        startOn("on");
        host.uid = 10124;
        host.tables = new String[]{TABLE_HEADER + listenLine(5555, 2000), ""};
        host.responder = line -> new ShellRunner.Result(255, "local adb: UNREACHABLE", false);
        // accepted: adbd answers the connect, the failure was something else; unknown: a timeout proves nothing
        for (CanaryResult r : new CanaryResult[]{CanaryResult.ACCEPTED, CanaryResult.UNKNOWN}) {
            host.connectResult = r;
            runAll(runner, 1);
            assertEquals("adbd_away", runner.machine().reason());
            assertEquals("soft", runner.machine().failure());
            runAll(runner, 5);
        }
    }

    @Test
    public void adbdAwayStaysSoftWhenProcCannotBeRead() {
        startOn("on");
        host.uid = 10124;
        host.connectResult = CanaryResult.REFUSED;
        host.tables = new String[]{null, null};
        host.responder = line -> new ShellRunner.Result(255, "local adb: UNREACHABLE", false);
        runAll(runner, 1);
        assertEquals("adbd_away", runner.machine().reason());
        assertEquals("soft", runner.machine().failure());
        assertTrue(host.connects.isEmpty());
    }

    @Test
    public void aRefusedConnectToAPortThatIsNotListeningIsNotLockedOut() {
        startOn("on");
        host.uid = 10124;
        host.connectResult = CanaryResult.REFUSED;
        // readable, but adbd is not in LISTEN: plain adbd_away (a closed adbd refuses too)
        host.tables = new String[]{TABLE_HEADER, ""};
        host.responder = line -> new ShellRunner.Result(255, "local adb: UNREACHABLE", false);
        runAll(runner, 1);
        assertEquals("adbd_away", runner.machine().reason());
        assertTrue(host.connects.isEmpty());
    }

    @Test
    public void aMissingIpv6TableMakesTheV4HalfTheFenceWithoutAFailure() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.responder = line -> {
            // v4 is loaded, the v6 half is not: its canary still accepts
            canaries.answer = new Canaries(CanaryResult.REFUSED, CanaryResult.REFUSED, CanaryResult.ACCEPTED);
            return new ShellRunner.Result(1, "ibx_v4_done\nip6tables-restore v1.8 (legacy): can't initialize ip6tables "
                    + "table `filter': Table does not exist (do you need to insmod?)", false);
        };
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals(FenceState.APPLIED, runner.machine().state());
        assertEquals("v6_unavailable", runner.machine().reason());
        assertNull(runner.machine().failure());
        assertEquals(0, runner.machine().hardFailureBoots());
        assertTrue(runner.machine().fencePossible());
        assertEquals("v6_unavailable", host.payloads.get(host.payloads.size() - 1).get("reason"));
        runAll(runner, 10);
        assertEquals("no more root runs while the v4 canaries refuse", 1, host.commands.size());
        assertTrue(runner.machine().fenced());
    }

    @Test
    public void anyOtherIpv6FailureIsStillHardV6Failed() {
        host.settings = FenceSettings.parse("on", "su", null, null);
        host.result = new ShellRunner.Result(1, "ibx_v4_done\nip6tables-restore: line 3 failed", false);
        store.markProvisioned();
        runAll(runner, 1);
        assertEquals("v6_failed", runner.machine().reason());
        assertEquals("hard", runner.machine().failure());
        assertEquals(1, runner.machine().hardFailureBoots());
    }

    @Test
    public void threeFailedRemovesEndInHardRemoveFailed() {
        startOn("on");
        host.settings = FenceSettings.parse("off", "su", null, null);
        host.result = new ShellRunner.Result(1, "ibx_remove_incomplete", false);
        host.responder = null;
        int before = host.commands.size();
        runAll(runner, 1);
        runAll(runner, 5);
        runAll(runner, 5);
        assertEquals(before + 3, host.commands.size());
        assertEquals("remove_failed", runner.machine().reason());
        assertEquals("hard", runner.machine().failure());
        runAll(runner, 30);
        assertEquals(before + 3, host.commands.size());
    }

    @Test
    public void snapshotIsAnImmutableCopyThatNeverWaitsForARun() throws Exception {
        host.settings = FenceSettings.parse("on", "su", null, null);
        store.markProvisioned();
        runAll(runner, 1);
        Map<String, Object> snap = runner.snapshot();
        assertNotNull(snap);
        assertEquals("applied", snap.get("state"));
        try {
            snap.put("x", 1);
            org.junit.Assert.fail("the snapshot must be read-only");
        } catch (UnsupportedOperationException expected) {
            // fine
        }
        // a run that never returns (its host call blocks): snapshot still answers at once, another run gives up
        final java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        FakeHost blocking = new FakeHost() {
            @Override
            public FenceSettings settings() {
                inside.countDown();
                try {
                    release.await(20, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return super.settings();
            }
        };
        final FenceRunner r = new FenceRunner(blocking, new FenceStore(new File(tmp.getRoot(), "b.txt")),
                new FakeCanaries());
        r.lockWaitMs(200);
        java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newCachedThreadPool(run -> {
            Thread t = new Thread(run);
            t.setDaemon(true);
            return t;
        });
        try {
            java.util.concurrent.Future<?> stuck = ex.submit(() -> r.run(FenceRunner.Trigger.TICK));
            assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertNull("fence is off and nothing loaded: null, and no waiting", ex.submit(r::snapshot).get(2,
                    java.util.concurrent.TimeUnit.SECONDS));
            long t0 = System.nanoTime();
            assertNull(ex.submit(() -> r.run(FenceRunner.Trigger.TICK)).get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue("gave up after the lock wait", (System.nanoTime() - t0) / 1_000_000L < 4_000);
            assertFalse(stuck.isDone());
        } finally {
            release.countDown();
            ex.shutdownNow();
        }
    }
}
