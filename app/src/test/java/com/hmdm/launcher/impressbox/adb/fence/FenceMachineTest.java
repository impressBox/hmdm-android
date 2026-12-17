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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class FenceMachineTest {

    private static final long MIN = 60_000L;
    private static final CanaryResult R = CanaryResult.REFUSED;
    private static final CanaryResult A = CanaryResult.ACCEPTED;
    private static final CanaryResult U = CanaryResult.UNKNOWN;

    private static FenceSettings on(String route) {
        return FenceSettings.parse("on", route, null, null);
    }

    private static FenceSettings watch(String route) {
        return FenceSettings.parse("watch", route, null, null);
    }

    private static FenceMachine.Inputs in(FenceSettings s, boolean provisioned, Canaries c, long boot) {
        return new FenceMachine.Inputs(s, provisioned, c, boot, 40_000, false);
    }

    private static Canaries c(CanaryResult a, CanaryResult b, CanaryResult d) {
        return new Canaries(a, b, d);
    }

    private static final Canaries ALL_GONE = c(A, A, A);

    private static void assertState(FenceState s, FenceMachine.Decision d) {
        assertEquals(s, d.state);
    }

    // ---- off

    @Test
    public void offNeverAsksForRootWhatEverTheInputs() {
        FenceMachine m = new FenceMachine();
        FenceSettings off = FenceSettings.defaults();
        Canaries[] all = {null, ALL_GONE, Canaries.allRefused(), c(U, U, U), c(R, A, R)};
        long now = 0;
        for (long boot = 1; boot <= 4; boot++) {
            for (Canaries cs : all) {
                for (String route : new String[]{"none", "su", "adbd_root"}) {
                    for (boolean prov : new boolean[]{false, true}) {
                        FenceSettings s = FenceSettings.parse(null, route, null, null);
                        FenceMachine.Decision d = m.tick(in(s, prov, cs, boot), now += MIN);
                        assertEquals(FenceMachine.Action.NONE, d.action);
                        assertState(FenceState.OFF, d);
                        assertFalse(d.report);
                    }
                }
            }
        }
        assertEquals(FenceMachine.Action.NONE, m.tick(in(off, true, ALL_GONE, 9), now).action);
        assertEquals(0, m.hardFailureBoots());
    }

    @Test
    public void offAfterAnApplyRemovesOnceAndAtOnce() {
        FenceMachine m = applied(on("su"), 1, 1000);
        FenceMachine.Decision d = m.tick(in(FenceSettings.parse("off", "su", null, null), true, null, 1), 1100);
        assertEquals(FenceMachine.Action.REMOVE, d.action);
        d = m.onRootResult(FenceMachine.Action.REMOVE, RootOutcome.ok(), 1100);
        assertState(FenceState.OFF, d);
        assertTrue(d.report);
        assertEquals(FenceMachine.Action.NONE, m.tick(in(FenceSettings.parse("off", "su", null, null), true, null, 1), 1200).action);
        assertFalse(m.persisted().rulesApplied);
    }

    @Test
    public void offWithoutAWayToRootCannotRemoveAndSaysSo() {
        FenceMachine m = new FenceMachine(new FenceMachine.Persisted(0, 0, true));
        FenceMachine.Decision d = m.tick(in(FenceSettings.defaults(), true, null, 1), 10);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertState(FenceState.FAILED, d);
        assertEquals("no_root_route", d.reason);
        assertEquals("hard", d.failure);
    }

    @Test
    public void removeSoftFailureRetriesAfterFiveMinutes() {
        FenceMachine m = applied(on("su"), 1, 1000);
        FenceSettings off = FenceSettings.parse("off", "su", null, null);
        assertEquals(FenceMachine.Action.REMOVE, m.tick(in(off, true, null, 1), 2000).action);
        m.onRootResult(FenceMachine.Action.REMOVE, RootOutcome.soft("lock_busy"), 2000);
        assertEquals(FenceMachine.Action.WAIT, m.tick(in(off, true, null, 1), 2000 + 4 * MIN).action);
        assertEquals(FenceMachine.Action.REMOVE, m.tick(in(off, true, null, 1), 2000 + 5 * MIN).action);
    }

    // ---- start

    @Test
    public void notProvisionedAppliesNothing() {
        FenceMachine m = new FenceMachine();
        FenceMachine.Decision d = m.tick(in(on("su"), false, null, 1), 10);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertState(FenceState.OFF, d);
        assertEquals("not_provisioned", d.reason);
        assertTrue(d.report);
        d = m.tick(in(on("su"), true, null, 1), 20);
        assertEquals(FenceMachine.Action.APPLY, d.action);
    }

    @Test
    public void firstLookOfABootAppliesThenAppliedWithTheTime() {
        FenceMachine m = new FenceMachine();
        FenceMachine.Decision d = m.tick(new FenceMachine.Inputs(on("su"), true, null, 7, 41_250, false), 100);
        assertEquals(FenceMachine.Action.APPLY, d.action);
        d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 100);
        assertState(FenceState.APPLIED, d);
        assertTrue(d.report);
        assertEquals(41_250, m.appliedAfterMs());
        assertEquals(0, m.reapplies());
        assertTrue(m.persisted().rulesApplied);
    }

    @Test
    public void watchModeReportsWatchingNotApplied() {
        FenceMachine m = new FenceMachine();
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(watch("su"), true, null, 1), 0).action);
        assertState(FenceState.WATCHING, m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 0));
        assertEquals(FenceMachine.Action.NONE, m.tick(in(watch("su"), true, Canaries.allRefused(), 1), MIN).action);
        assertEquals(FenceState.WATCHING, m.state());
    }

    @Test
    public void rulesAlreadyThereAtFirstLookNeedNoRoot() {
        FenceMachine m = new FenceMachine();
        FenceMachine.Decision d = m.tick(in(on("su"), true, Canaries.allRefused(), 1), 0);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertState(FenceState.APPLIED, d);
        assertTrue(d.report);
        assertEquals(40_000, m.appliedAfterMs());
        assertTrue(m.persisted().rulesApplied);
    }

    // ---- canaries

    @Test
    public void aMissingHalfIsReappliedAndReported() {
        FenceMachine m = applied(on("su"), 1, 0);
        FenceMachine.Decision d = m.tick(in(on("su"), true, c(A, R, R), 1), 10 * MIN);
        assertEquals(FenceMachine.Action.APPLY, d.action);
        d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 10 * MIN);
        assertState(FenceState.REAPPLIED, d);
        assertTrue(d.report);
        assertEquals(1, m.reapplies());
        assertEquals(FenceMachine.Action.NONE, m.tick(in(on("su"), true, Canaries.allRefused(), 1), 11 * MIN).action);
        assertEquals(FenceState.REAPPLIED, m.state());
    }

    @Test
    public void unknownIsNotGone() {
        FenceMachine m = applied(on("su"), 1, 0);
        FenceMachine.Decision d = m.tick(in(on("su"), true, c(R, U, R), 1), 10 * MIN);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertState(FenceState.APPLIED, d);
        assertFalse(d.report);
    }

    @Test
    public void allThreeGoneAtOnceIsOneApply() {
        FenceMachine m = applied(on("su"), 1, 0);
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, ALL_GONE, 1), 10 * MIN).action);
    }

    @Test
    public void aNewBootAppliesAgainEvenIfTheLastBootWasFine() {
        FenceMachine m = applied(on("su"), 1, 0);
        FenceMachine.Decision d = m.tick(in(on("su"), true, null, 2), 100 * MIN);
        assertEquals(FenceMachine.Action.APPLY, d.action);
        d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 100 * MIN);
        assertState(FenceState.APPLIED, d);
        assertEquals(0, m.reapplies());
    }

    @Test
    public void successRightAfterAnApplyThatLeftAHalfMissingDoesNotHammerRoot() {
        FenceMachine m = applied(on("su"), 1, 0);
        FenceMachine.Decision d = m.tick(in(on("su"), true, c(A, R, R), 1), 1000);
        assertEquals(FenceMachine.Action.WAIT, d.action);
        assertState(FenceState.FAILED, d);
        assertEquals("canary_missing_after_apply", d.reason);
        assertEquals("soft", d.failure);
        assertEquals(FenceMachine.Action.WAIT, m.tick(in(on("su"), true, c(A, R, R), 1), 4 * MIN).action);
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, c(A, R, R), 1), 5 * MIN).action);
    }

    // ---- failures

    @Test
    public void softFailureRetriesAfterFiveMinutes() {
        FenceMachine m = new FenceMachine();
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, null, 1), 0).action);
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("lock_busy"), 0);
        assertState(FenceState.FAILED, d);
        assertEquals("lock_busy", d.reason);
        assertEquals("soft", d.failure);
        assertTrue(d.report);
        FenceMachine.Decision w = m.tick(in(on("su"), true, ALL_GONE, 1), 5 * MIN - 1);
        assertEquals(FenceMachine.Action.WAIT, w.action);
        assertEquals(5 * MIN, w.waitUntilMs);
        assertFalse(w.report);
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, ALL_GONE, 1), 5 * MIN).action);
        assertEquals(0, m.hardFailureBoots());
        d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 5 * MIN);
        assertState(FenceState.APPLIED, d);
        assertNull(d.failure);
    }

    @Test
    public void hardFailureWaitsForTheNextBootAndIsCountedOncePerBoot() {
        FenceMachine m = new FenceMachine();
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, null, 1), 0).action);
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.hard("no_match"), 0);
        assertEquals("hard", d.failure);
        assertEquals(1, m.hardFailureBoots());
        for (int i = 1; i < 50; i++) {
            assertEquals(FenceMachine.Action.WAIT, m.tick(in(on("su"), true, ALL_GONE, 1), i * 10 * MIN).action);
        }
        assertEquals(1, m.hardFailureBoots());
        assertTrue(m.fencePossible());
        // next boot: one more try
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, null, 2), 1000 * MIN).action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.hard("no_match"), 1000 * MIN);
        assertEquals(2, m.hardFailureBoots());
        assertTrue(m.fencePossible());
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, null, 3), 2000 * MIN).action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.hard("no_match"), 2000 * MIN);
        assertEquals(3, m.hardFailureBoots());
        assertFalse(m.fencePossible());
    }

    @Test
    public void aSuccessClearsTheHardBootCount() {
        FenceMachine m = new FenceMachine(new FenceMachine.Persisted(2, 5, false));
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, null, 6), 0).action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 0);
        assertEquals(0, m.hardFailureBoots());
        assertTrue(m.fencePossible());
    }

    @Test
    public void noRootRouteIsAHardFailureWithoutAnyAttempt() {
        FenceMachine m = new FenceMachine();
        FenceMachine.Decision d = m.tick(in(on("none"), true, null, 1), 0);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertState(FenceState.FAILED, d);
        assertEquals("no_root_route", d.reason);
        assertEquals("hard", d.failure);
        assertEquals(1, m.hardFailureBoots());
        m.tick(in(on("none"), true, null, 1), MIN);
        assertEquals(1, m.hardFailureBoots());
        m.tick(in(on("none"), true, null, 2), 2 * MIN);
        assertEquals(2, m.hardFailureBoots());
    }

    @Test
    public void noRootRouteButTheRulesAreThereIsStillFine() {
        FenceMachine m = new FenceMachine();
        assertState(FenceState.APPLIED, m.tick(in(on("none"), true, Canaries.allRefused(), 1), 0));
    }

    @Test
    public void adbdRootStubFailsHardAsUnsupported() {
        FenceMachine m = new FenceMachine();
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("adbd_root"), true, null, 1), 0).action);
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.APPLY,
                new AdbdRootExecutor().run("x", 1), 0);
        assertEquals("unsupported_route", d.reason);
        assertEquals("hard", d.failure);
    }

    @Test
    public void deferredWhileAForeignSessionIsOpenOnlyOnAdbdRoot() {
        FenceMachine m = applied(on("adbd_root"), 1, 0);
        FenceMachine.Inputs withSession = new FenceMachine.Inputs(on("adbd_root"), true, ALL_GONE, 1, 0, true);
        FenceMachine.Decision d = m.tick(withSession, 10 * MIN);
        assertEquals(FenceMachine.Action.WAIT, d.action);
        assertState(FenceState.MISSING_DEFERRED, d);
        assertEquals(40 * MIN, d.waitUntilMs);
        assertTrue(d.report);
        assertEquals(FenceMachine.Action.WAIT, m.tick(withSession, 39 * MIN).action);
        // session gone: apply at once
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("adbd_root"), true, ALL_GONE, 1), 41 * MIN).action);
    }

    @Test
    public void deferralEndsAfterThirtyMinutes() {
        FenceMachine m = applied(on("adbd_root"), 1, 0);
        FenceMachine.Inputs withSession = new FenceMachine.Inputs(on("adbd_root"), true, ALL_GONE, 1, 0, true);
        assertEquals(FenceMachine.Action.WAIT, m.tick(withSession, 10 * MIN).action);
        assertEquals(FenceMachine.Action.APPLY, m.tick(withSession, 40 * MIN).action);
    }

    @Test
    public void suNeverWaitsForASession() {
        FenceMachine m = applied(on("su"), 1, 0);
        FenceMachine.Inputs withSession = new FenceMachine.Inputs(on("su"), true, ALL_GONE, 1, 0, true);
        assertEquals(FenceMachine.Action.APPLY, m.tick(withSession, 10 * MIN).action);
    }

    @Test
    public void reportIsOnlyOnChange() {
        FenceMachine m = new FenceMachine();
        FenceMachine.Decision d = m.tick(in(on("su"), true, null, 1), 0);
        assertFalse(d.report);
        d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 0);
        assertTrue(d.report);
        assertFalse(m.tick(in(on("su"), true, Canaries.allRefused(), 1), MIN).report);
        assertFalse(m.tick(in(on("su"), true, Canaries.allRefused(), 1), 2 * MIN).report);
    }

    @Test
    public void restartKeepsTheHardCountAndTheAppliedFlag() {
        FenceMachine m = applied(on("su"), 3, 0);
        FenceMachine.Persisted p = m.persisted();
        assertTrue(p.rulesApplied);
        FenceMachine again = new FenceMachine(p);
        // after a launcher restart in the same boot the rules are there: no root
        assertEquals(FenceMachine.Action.NONE, again.tick(in(on("su"), true, Canaries.allRefused(), 3), 0).action);
        assertTrue(again.persisted().rulesApplied);
    }

    /** A machine that applied successfully at the first look of the given boot, at time {@code now}. */
    private static FenceMachine applied(FenceSettings s, long boot, long now) {
        FenceMachine m = new FenceMachine();
        FenceMachine.Decision d = m.tick(in(s, true, null, boot), now);
        assertEquals(FenceMachine.Action.APPLY, d.action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), now);
        return m;
    }
}
