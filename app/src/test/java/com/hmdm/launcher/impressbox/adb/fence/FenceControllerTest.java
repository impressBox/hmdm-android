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

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class FenceControllerTest {

    private static final long MIN = 60_000L;

    private static class CountingRoot implements RootExecutor {
        final List<String> scripts = new ArrayList<>();
        RootOutcome next = RootOutcome.ok();

        @Override
        public String route() {
            return "su";
        }

        @Override
        public RootOutcome run(String script, long timeoutMs) {
            scripts.add(script);
            return next;
        }
    }

    private static final FenceController.Env ENV =
            new FenceController.Env(Arrays.asList(5555), 47155, 47156, 10123);

    private static FenceMachine.Inputs in(FenceSettings s, Canaries c, long boot) {
        return new FenceMachine.Inputs(s, true, c, boot, 1000, false);
    }

    @Test
    public void defaultSettingsNeverCallRoot() {
        CountingRoot root = new CountingRoot();
        FenceController ctl = new FenceController(new FenceMachine());
        FenceSettings s = FenceSettings.defaults();
        Canaries[] cs = {null, Canaries.allRefused(), new Canaries(CanaryResult.ACCEPTED, CanaryResult.ACCEPTED,
                CanaryResult.ACCEPTED)};
        long now = 0;
        for (long boot = 1; boot < 6; boot++) {
            for (Canaries c : cs) {
                FenceMachine.Decision d = ctl.step(in(s, c, boot), now += MIN, ENV, root);
                assertEquals(FenceMachine.Action.NONE, d.action);
                assertFalse(d.report);
            }
        }
        // the same with an su route configured but the firewall left off
        s = FenceSettings.parse(null, "su", null, null);
        ctl.step(in(s, null, 9), now += MIN, ENV, root);
        assertEquals(0, root.scripts.size());
    }

    @Test
    public void applyRunsTheScriptOnceAndReportsTheState() {
        CountingRoot root = new CountingRoot();
        FenceController ctl = new FenceController(new FenceMachine());
        FenceSettings s = FenceSettings.parse("on", "su", "10.8.0.0/16", "192.0.2.9");
        FenceMachine.Decision d = ctl.step(in(s, null, 1), 0, ENV, root);
        assertEquals(1, root.scripts.size());
        assertEquals(FenceState.APPLIED, d.state);
        assertTrue(d.report);
        String script = root.scripts.get(0);
        assertTrue(script.contains("-A ibx_adb_in -s 192.0.2.9 -j DROP"));
        assertTrue(script.contains("-A ibx_adb_in -i tun+ -s 10.8.0.0/16 -j RETURN"));
        assertTrue(script.contains("--uid-owner 10123"));
        // rules there now: no more root
        d = ctl.step(in(s, Canaries.allRefused(), 1), MIN, ENV, root);
        assertEquals(1, root.scripts.size());
        assertFalse(d.report);
    }

    @Test
    public void failureComesBackAsAReport() {
        CountingRoot root = new CountingRoot();
        root.next = RootOutcome.hard("no_su");
        FenceController ctl = new FenceController(new FenceMachine());
        FenceSettings s = FenceSettings.parse("on", "su", null, null);
        FenceMachine.Decision d = ctl.step(in(s, null, 1), 0, ENV, root);
        assertEquals(FenceState.FAILED, d.state);
        assertEquals("no_su", d.reason);
        assertEquals("hard", d.failure);
        assertTrue(d.report);
        ctl.step(in(s, null, 1), 20 * MIN, ENV, root);
        assertEquals(1, root.scripts.size());
    }

    @Test
    public void offAfterOnRemovesWithTheRemoveScript() {
        CountingRoot root = new CountingRoot();
        FenceController ctl = new FenceController(new FenceMachine());
        ctl.step(in(FenceSettings.parse("on", "su", null, null), null, 1), 0, ENV, root);
        FenceMachine.Decision d = ctl.step(in(FenceSettings.parse("off", "su", null, null), null, 1), MIN, ENV, root);
        assertEquals(2, root.scripts.size());
        assertEquals(FenceRules.removeScript(), root.scripts.get(1));
        assertEquals(FenceState.OFF, d.state);
        assertTrue(d.report);
    }

    @Test
    public void routeNoneOrStubNeverReachesTheSuRunner() {
        final int[] runs = {0};
        ShellRunner runner = new ShellRunner() {
            @Override
            public Result run(String commandLine, long timeoutMs) {
                runs[0]++;
                return new Result(0, "", false);
            }
        };
        for (String route : new String[]{"none", "adbd_root"}) {
            FenceSettings s = FenceSettings.parse("on", route, null, null);
            FenceController ctl = new FenceController(new FenceMachine());
            FenceMachine.Decision d = ctl.step(in(s, null, 1), 0, ENV, RootRoutes.forRoute(s.route, runner));
            assertEquals(route, FenceState.FAILED, d.state);
            assertEquals("hard", d.failure);
        }
        assertEquals(0, runs[0]);
    }

    @Test
    public void thePersistHookSeesTheFlagBeforeRootRuns() {
        final List<Boolean> seen = new ArrayList<>();
        final List<FenceMachine.Persisted> saved = new ArrayList<>();
        FenceMachine machine = new FenceMachine();
        FenceController ctl = new FenceController(machine, saved::add);
        RootExecutor root = new RootExecutor() {
            @Override
            public String route() {
                return "su";
            }

            @Override
            public RootOutcome run(String script, long timeoutMs) {
                seen.add(!saved.isEmpty() && saved.get(saved.size() - 1).rulesApplied);
                return RootOutcome.ok();
            }
        };
        ctl.step(in(FenceSettings.parse("on", "su", null, null), null, 1), 0, ENV, root);
        assertEquals(1, seen.size());
        assertTrue(seen.get(0));
        // nothing is saved for a tick that does not ask for root
        int n = saved.size();
        ctl.step(in(FenceSettings.parse("on", "su", null, null), Canaries.allRefused(), 1), MIN, ENV, root);
        assertEquals(n, saved.size());
    }

    @Test
    public void watchRetriesWithoutLogAndOnlyTheSecondResultCounts() {
        CountingRoot root = new CountingRoot() {
            @Override
            public RootOutcome run(String script, long timeoutMs) {
                scripts.add(script);
                return script.contains("LOG") ? RootOutcome.hard("no_match") : RootOutcome.ok();
            }
        };
        FenceMachine machine = new FenceMachine();
        FenceController ctl = new FenceController(machine);
        FenceMachine.Decision d = ctl.step(in(FenceSettings.parse("watch", "su", null, null), null, 1), 0, ENV, root);
        assertEquals(2, root.scripts.size());
        assertTrue(root.scripts.get(0).contains("LOG"));
        assertFalse(root.scripts.get(1).contains("LOG"));
        assertEquals(FenceState.WATCHING, d.state);
        assertEquals(0, machine.hardFailureBoots());
        assertTrue(machine.fencePossible());
    }

    @Test
    public void v6FailureInWatchAlsoRetriesWithoutLogButOtherFailuresDoNot() {
        CountingRoot root = new CountingRoot();
        root.next = RootOutcome.hard("v6_failed");
        FenceController ctl = new FenceController(new FenceMachine());
        FenceMachine.Decision d = ctl.step(in(FenceSettings.parse("watch", "su", null, null), null, 1), 0, ENV, root);
        assertEquals(2, root.scripts.size());
        assertEquals("v6_failed", d.reason);

        CountingRoot other = new CountingRoot();
        other.next = RootOutcome.hard("no_su");
        new FenceController(new FenceMachine()).step(in(FenceSettings.parse("watch", "su", null, null), null, 1), 0, ENV,
                other);
        assertEquals(1, other.scripts.size());

        CountingRoot soft = new CountingRoot();
        soft.next = RootOutcome.soft("lock_busy");
        new FenceController(new FenceMachine()).step(in(FenceSettings.parse("watch", "su", null, null), null, 1), 0, ENV,
                soft);
        assertEquals(1, soft.scripts.size());
    }

    @Test
    public void theLocalRefusedCheckIsAskedOnlyAfterASoftAdbdAway() {
        CountingRoot root = new CountingRoot();
        FenceController ctl = new FenceController(new FenceMachine());
        FenceSettings s = FenceSettings.parse("on", "su", null, null);
        final int[] asked = {0};
        root.next = RootOutcome.soft("lock_busy");
        ctl.step(in(s, null, 1).localRefused(() -> {
            asked[0]++;
            return true;
        }), MIN, ENV, root);
        assertEquals(0, asked[0]);
        root.next = RootOutcome.soft("adbd_away");
        FenceMachine.Decision d = ctl.step(in(s, null, 1).localRefused(() -> {
            asked[0]++;
            return false;
        }), 10 * MIN, ENV, root);
        assertEquals(1, asked[0]);
        assertEquals("adbd_away", d.reason);
    }
}
