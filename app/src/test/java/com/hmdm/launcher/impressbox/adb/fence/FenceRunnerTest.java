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

    private final class FakeHost implements FenceRunner.Host {
        FenceSettings settings = FenceSettings.defaults();
        long now = 1000;
        long bootId = 1;
        String[] tables = new String[0];
        final List<String> commands = new ArrayList<>();
        final List<FenceState> reports = new ArrayList<>();
        final List<Map<String, Object>> payloads = new ArrayList<>();
        int runnerRequests;
        ShellRunner.Result result = new ShellRunner.Result(0, "", false);

        @Override
        public FenceSettings settings() {
            return settings;
        }

        @Override
        public FenceController.Env env() {
            return new FenceController.Env(Arrays.asList(5555), 47155, 47156, 10123);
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
                return result;
            };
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
        assertEquals(1, canaries.checks);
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
    public void theProcTablesAreOnlyReadForTheAdbdRootRoute() {
        final int[] reads = {0};
        FakeHost h = new FakeHost() {
            @Override
            public String[] procNetTables() {
                reads[0]++;
                return super.procNetTables();
            }
        };
        h.settings = FenceSettings.parse("on", "su", null, null);
        store.markProvisioned();
        new FenceRunner(h, store, canaries).run(FenceRunner.Trigger.BOOT);
        assertEquals(0, reads[0]);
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
}
