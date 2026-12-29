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

    // ---- R4.3a3: the review fixes

    private static FenceMachine.Inputs inFp(FenceSettings s, Canaries c, long boot, String fp) {
        return new FenceMachine.Inputs(s, true, c, boot, 40_000, false).fingerprint(fp);
    }

    /** A machine applied with the given fingerprint at the given boot. */
    private static FenceMachine appliedWith(FenceSettings s, long boot, String fp) {
        FenceMachine m = new FenceMachine();
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(s, null, boot, fp), 0).action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 0);
        return m;
    }

    @Test
    public void b1WatchToOnAppliesAlthoughEveryCanaryRefuses() {
        FenceMachine m = appliedWith(watch("su"), 1, "watch|A");
        assertEquals(FenceMachine.Action.NONE,
                m.tick(inFp(watch("su"), Canaries.allRefused(), 1, "watch|A"), MIN).action);
        FenceMachine.Decision d = m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|A"), 2 * MIN);
        assertEquals(FenceMachine.Action.APPLY, d.action);
        d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 2 * MIN);
        assertState(FenceState.REAPPLIED, d);
        assertEquals(FenceMachine.Action.NONE,
                m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|A"), 3 * MIN).action);
    }

    @Test
    public void b1OnToWatchAppliesToo() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        FenceMachine.Decision d = m.tick(inFp(watch("su"), Canaries.allRefused(), 1, "watch|A"), MIN);
        assertEquals(FenceMachine.Action.APPLY, d.action);
        assertState(FenceState.WATCHING, m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), MIN));
    }

    @Test
    public void b1AChangedNetOrPortsOrUidAppliesAgain() {
        for (String changed : new String[]{"on|net2", "on|ports2", "on|uid2"}) {
            FenceMachine m = appliedWith(on("su"), 1, "on|A");
            assertEquals(changed, FenceMachine.Action.APPLY,
                    m.tick(inFp(on("su"), Canaries.allRefused(), 1, changed), MIN).action);
        }
    }

    @Test
    public void b1ASameFingerprintNeedsNoRootAndAParamChangeRightAfterAnApplyIsNotHeldBack() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        assertEquals(FenceMachine.Action.NONE, m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|A"), 1000).action);
        // the setting changes within five minutes of the apply: the "no hammering" pause is for a missing half only
        FenceMachine.Decision d = m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|B"), 2000);
        assertEquals(FenceMachine.Action.APPLY, d.action);
    }

    @Test
    public void b1ARestartKeepsTheFingerprintSoNothingIsAppliedTwice() {
        FenceMachine m = appliedWith(on("su"), 4, "on|A");
        FenceMachine again = new FenceMachine(m.persisted());
        assertEquals(FenceMachine.Action.NONE,
                again.tick(inFp(on("su"), Canaries.allRefused(), 4, "on|A"), 0).action);
        assertEquals(FenceMachine.Action.APPLY,
                new FenceMachine(m.persisted()).tick(inFp(on("su"), Canaries.allRefused(), 4, "on|B"), 0).action);
    }

    @Test
    public void b1AfterAFailedApplyTheFingerprintIsUnknownSoItIsAppliedAgainWhenAllowed() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|B"), MIN).action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("lock_busy"), MIN);
        assertNull(m.persisted().fingerprint);
        assertEquals(FenceMachine.Action.WAIT, m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|B"), 2 * MIN).action);
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|B"), 6 * MIN).action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 6 * MIN);
        assertEquals("on|B", m.persisted().fingerprint);
    }

    @Test
    public void s1TheFlagIsSetByTheDecisionNotByTheResult() {
        FenceMachine m = new FenceMachine();
        assertFalse(m.persisted().rulesApplied);
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, null, 7), 0).action);
        // before any result: the rules may be loaded
        assertTrue(m.persisted().rulesApplied);
        assertEquals(7, m.persisted().appliedBoot);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.hard("no_match"), 0);
        assertTrue(m.persisted().rulesApplied);
        // so off removes after a failed apply as well
        FenceSettings off = FenceSettings.parse("off", "su", null, null);
        assertEquals(FenceMachine.Action.REMOVE, m.tick(in(off, true, null, 7), MIN).action);
    }

    @Test
    public void s1ANewBootClearsTheFlagWithoutRoot() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        FenceSettings off = FenceSettings.parse("off", "none", null, null);
        FenceMachine.Decision d = m.tick(in(off, true, null, 2), 100 * MIN);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertState(FenceState.OFF, d);
        assertFalse(m.persisted().rulesApplied);
        assertNull(m.persisted().fingerprint);
        assertEquals(0, m.hardFailureBoots());
        // and again at the next boots: still quiet, no hard failure counted
        for (long boot = 3; boot < 8; boot++) {
            assertEquals(FenceMachine.Action.NONE, m.tick(in(off, true, null, boot), boot * 100 * MIN).action);
        }
        assertEquals(0, m.hardFailureBoots());
        assertTrue(m.fencePossible());
    }

    @Test
    public void s1OffWithNoRouteInTheSameBootStillSaysItCannotRemove() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        FenceMachine.Decision d = m.tick(in(FenceSettings.parse("off", "none", null, null), true, null, 1), MIN);
        assertEquals("no_root_route", d.reason);
        assertEquals("hard", d.failure);
    }

    @Test
    public void s1AHardBlockFromAnEarlierApplyDoesNotBlockRemoveOnceTheModeChanged() {
        FenceMachine m = new FenceMachine();
        m.tick(in(on("su"), true, null, 1), 0);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.hard("no_match"), 0);
        assertEquals(FenceMachine.Action.WAIT, m.tick(in(on("su"), true, null, 1), MIN).action);
        FenceSettings off = FenceSettings.parse("off", "su", null, null);
        assertEquals(FenceMachine.Action.REMOVE, m.tick(in(off, true, null, 1), 2 * MIN).action);
    }

    @Test
    public void s1AFailedRemoveIsReportedAndKeepsTheFlag() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        FenceSettings off = FenceSettings.parse("off", "su", null, null);
        assertEquals(FenceMachine.Action.REMOVE, m.tick(in(off, true, null, 1), MIN).action);
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.REMOVE, RootOutcome.soft("remove_failed"), MIN);
        assertState(FenceState.FAILED, d);
        assertEquals("remove_failed", d.reason);
        assertTrue(d.report);
        assertTrue(m.persisted().rulesApplied);
    }

    @Test
    public void s1AGoodRemoveClearsEverythingAboutTheRules() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        FenceSettings off = FenceSettings.parse("off", "su", null, null);
        m.tick(in(off, true, null, 1), MIN);
        m.onRootResult(FenceMachine.Action.REMOVE, RootOutcome.ok(), MIN);
        assertFalse(m.persisted().rulesApplied);
        assertNull(m.persisted().fingerprint);
        assertEquals(Long.MIN_VALUE, m.persisted().appliedBoot);
    }

    @Test
    public void s2ARouteChangeClearsTheHardBlockAndTheBootCount() {
        FenceMachine m = new FenceMachine();
        m.tick(in(on("none"), true, null, 1), 0);
        assertEquals(1, m.hardFailureBoots());
        assertEquals(FenceMachine.Action.WAIT, m.tick(in(on("none"), true, null, 1), MIN).action);
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, null, 1), 2 * MIN).action);
        assertEquals(0, m.hardFailureBoots());
    }

    @Test
    public void s2AModeChangeClearsTheBlockAndTheSameBootCanCountAgain() {
        FenceMachine m = new FenceMachine();
        m.tick(in(on("su"), true, null, 1), 0);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.hard("no_match"), 0);
        assertEquals(1, m.hardFailureBoots());
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(watch("su"), true, null, 1), MIN).action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.hard("no_su"), MIN);
        // counted for the mode in force, once for this boot
        assertEquals(1, m.hardFailureBoots());
    }

    @Test
    public void s2ASettingChangeThatKeepsModeAndRouteDoesNotClearTheBlock() {
        FenceMachine m = new FenceMachine();
        m.tick(inFp(on("su"), null, 1, "a"), 0);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.hard("no_match"), 0);
        assertEquals(FenceMachine.Action.WAIT, m.tick(inFp(on("su"), null, 1, "b"), MIN).action);
    }

    @Test
    public void s2TheConfigSurvivesARestart() {
        FenceMachine m = new FenceMachine();
        m.tick(in(on("none"), true, null, 1), 0);
        FenceMachine again = new FenceMachine(m.persisted());
        assertEquals(1, again.hardFailureBoots());
        // the route changed while the launcher was not running
        assertEquals(FenceMachine.Action.APPLY, again.tick(in(on("su"), true, null, 1), MIN).action);
        assertEquals(0, again.hardFailureBoots());
    }

    @Test
    public void s3AdbdAwayIsSoftAndASessionRunIgnoresThePause() {
        FenceMachine m = new FenceMachine();
        m.tick(in(on("su"), true, null, 1), 0);
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("adbd_away"), 0);
        assertEquals("adbd_away", d.reason);
        assertEquals("soft", d.failure);
        assertEquals(FenceMachine.Action.WAIT, m.tick(in(on("su"), true, null, 1), MIN).action);
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, null, 1).session(true), MIN).action);
    }

    @Test
    public void s3AnotherSoftReasonIsNotSkippedByASession() {
        FenceMachine m = new FenceMachine();
        m.tick(in(on("su"), true, null, 1), 0);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("lock_busy"), 0);
        assertEquals(FenceMachine.Action.WAIT, m.tick(in(on("su"), true, null, 1).session(true), MIN).action);
    }

    @Test
    public void s4AfterThreeAppliesThatLeaveACanaryAcceptedItIsAHardFailureForTheBoot() {
        FenceMachine m = new FenceMachine();
        long now = 0;
        for (int n = 1; n <= 3; n++) {
            assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, ALL_GONE, 1), now).action);
            m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), now);
            FenceMachine.Decision d = m.onPostApply(c(R, A, R), now);
            assertState(FenceState.FAILED, d);
            assertEquals("canary_missing_after_apply", d.reason);
            assertEquals(n < 3 ? "soft" : "hard", d.failure);
            now += 5 * MIN;
        }
        assertEquals(FenceMachine.Action.WAIT, m.tick(in(on("su"), true, ALL_GONE, 1), now + 100 * MIN).action);
        assertEquals(1, m.hardFailureBoots());
        // the next boot tries again
        assertEquals(FenceMachine.Action.APPLY, m.tick(in(on("su"), true, null, 2), now + 200 * MIN).action);
    }

    @Test
    public void s4AGoodPostApplyReadEndsTheStreak() {
        FenceMachine m = new FenceMachine();
        long now = 0;
        for (int n = 0; n < 2; n++) {
            m.tick(in(on("su"), true, ALL_GONE, 1), now);
            m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), now);
            m.onPostApply(c(R, A, R), now);
            now += 5 * MIN;
        }
        m.tick(in(on("su"), true, ALL_GONE, 1), now);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), now);
        FenceMachine.Decision d = m.onPostApply(Canaries.allRefused(), now);
        assertEquals(FenceMachine.Action.NONE, d.action);
        now += 5 * MIN;
        // the streak starts again: one more bad apply is soft
        m.tick(in(on("su"), true, ALL_GONE, 1), now);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), now);
        assertEquals("soft", m.onPostApply(c(A, R, R), now).failure);
    }

    @Test
    public void s4UnknownAfterTheApplyChangesNothing() {
        FenceMachine m = new FenceMachine();
        m.tick(in(on("su"), true, null, 1), 0);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 0);
        FenceMachine.Decision d = m.onPostApply(c(R, U, R), 0);
        assertState(FenceState.APPLIED, d);
        assertFalse(d.report);
        assertState(FenceState.APPLIED, m.onPostApply(null, 0));
    }

    @Test
    public void s5UncoveredPortMeansNotFencedWithTheReason() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        FenceMachine.Decision d = m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|A").uncoveredPort(true), MIN);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertState(FenceState.FAILED, d);
        assertEquals("uncovered_port", d.reason);
        assertFalse(m.fenced());
        assertTrue(d.report);
        // no root loop: the same answer next minute, no report again
        d = m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|A").uncoveredPort(true), 2 * MIN);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertFalse(d.report);
        // covered again: fenced and applied
        d = m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|A"), 3 * MIN);
        assertState(FenceState.APPLIED, d);
        assertNull(d.reason);
        assertTrue(m.fenced());
    }

    @Test
    public void fencedIsFalseUntilAllThreeRefuseWithTheCurrentParameters() {
        FenceMachine m = new FenceMachine();
        assertFalse(m.fenced());
        m.tick(inFp(on("su"), c(R, A, R), 1, "on|A"), 0);
        assertFalse(m.fenced());
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 0);
        m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|A"), MIN);
        assertTrue(m.fenced());
        m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|B"), 2 * MIN);
        assertFalse(m.fenced());
    }

    @Test
    public void s6ASoftAdbdAwayWhileAdbdListensOnAFencedBoxIsLocalLockedOut() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|uid2"), MIN).action);
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("adbd_away"), MIN, true);
        assertState(FenceState.FAILED, d);
        assertEquals("local_locked_out", d.reason);
        assertEquals("hard", d.failure);
        assertEquals(FenceMachine.Action.WAIT, m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|uid2"), 2 * MIN).action);
    }

    @Test
    public void s6WithoutASignThatAdbdListensOrWithoutLoadedRulesItStaysAdbdAway() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|uid2"), MIN);
        assertEquals("adbd_away", m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("adbd_away"), MIN, false).reason);
        FenceMachine fresh = new FenceMachine();
        fresh.tick(inFp(on("su"), null, 1, "on|A"), 0);
        FenceMachine.Decision d = fresh.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("adbd_away"), 0, true);
        assertEquals("adbd_away", d.reason);
        assertEquals("soft", d.failure);
    }

    @Test
    public void s7AnUnknownFirewallValueKeepsTheStateAndRemovesNothing() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        FenceSettings observe = FenceSettings.parse("observe", "su", null, null);
        FenceMachine.Decision d = m.tick(in(observe, true, Canaries.allRefused(), 1), MIN);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertState(FenceState.APPLIED, d);
        assertEquals("bad_setting", d.reason);
        assertTrue(d.report);
        assertTrue(m.persisted().rulesApplied);
        // even with every canary gone nothing is applied or removed while the value is unknown
        d = m.tick(in(observe, true, ALL_GONE, 1), 2 * MIN);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertEquals("bad_setting", d.reason);
        // a good value brings the normal behaviour back
        d = m.tick(in(on("su"), true, Canaries.allRefused(), 1), 3 * MIN);
        assertNull(d.reason);
        assertState(FenceState.APPLIED, d);
    }

    @Test
    public void s7AnUnknownValueWithNothingLoadedSaysSoAndLoadsNothing() {
        FenceMachine m = new FenceMachine();
        FenceMachine.Decision d = m.tick(in(FenceSettings.parse("observe", "su", null, null), true, null, 1), 0);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertState(FenceState.OFF, d);
        assertEquals("bad_setting", d.reason);
        assertFalse(m.persisted().rulesApplied);
        // fixed to off: the reason is gone
        d = m.tick(in(FenceSettings.defaults(), true, null, 1), MIN);
        assertNull(d.reason);
        assertState(FenceState.OFF, d);
    }

    @Test
    public void paramsErrorIsAHardFailureWithItsReasonAndNoRoot() {
        FenceMachine m = new FenceMachine();
        FenceMachine.Decision d = m.tick(in(on("su"), true, ALL_GONE, 1).paramsError("port_conflict"), 0);
        assertEquals(FenceMachine.Action.NONE, d.action);
        assertEquals("port_conflict", d.reason);
        assertEquals("hard", d.failure);
    }

    /** A machine that applied successfully at the first look of the given boot, at time {@code now}. */
    private static FenceMachine applied(FenceSettings s, long boot, long now) {
        FenceMachine m = new FenceMachine();
        FenceMachine.Decision d = m.tick(in(s, true, null, boot), now);
        assertEquals(FenceMachine.Action.APPLY, d.action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), now);
        return m;
    }

    // ---- R4.3a4

    @Test
    public void r4a_aSessionRunThatFoundNoAdbdTriesAgainAtTheNextTick() {
        FenceMachine m = new FenceMachine();
        FenceMachine.Inputs session = inFp(on("su"), null, 1, "on|A").session(true);
        assertEquals(FenceMachine.Action.APPLY, m.tick(session, 0).action);
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("adbd_away"), 0, false);
        assertEquals("adbd_away", d.reason);
        assertEquals(FenceMachine.Action.WAIT, m.tick(inFp(on("su"), null, 1, "on|A"), 30_000).action);
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(on("su"), null, 1, "on|A"), 60_000).action);
    }

    @Test
    public void r4a_aTickRunThatFoundNoAdbdStillWaitsFiveMinutes() {
        FenceMachine m = new FenceMachine();
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(on("su"), null, 1, "on|A"), 0).action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("adbd_away"), 0, false);
        assertEquals(FenceMachine.Action.WAIT, m.tick(inFp(on("su"), null, 1, "on|A"), 2 * MIN).action);
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(on("su"), null, 1, "on|A"), 5 * MIN).action);
    }

    @Test
    public void r4a_otherSoftFailuresOfASessionRunKeepTheFiveMinutePause() {
        FenceMachine m = new FenceMachine();
        m.tick(inFp(on("su"), null, 1, "on|A").session(true), 0);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("lock_busy"), 0, false);
        assertEquals(FenceMachine.Action.WAIT, m.tick(inFp(on("su"), null, 1, "on|A"), 2 * MIN).action);
    }

    @Test
    public void r4a_threeFailedRemovesInARowAreAHardRemoveFailedForTheBoot() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        FenceSettings off = FenceSettings.parse("off", "su", null, null);
        long t = MIN;
        for (int i = 1; i <= 2; i++) {
            assertEquals(FenceMachine.Action.REMOVE, m.tick(in(off, true, null, 1), t).action);
            FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.REMOVE, RootOutcome.soft("remove_failed"), t);
            assertEquals("soft", d.failure);
            t += 5 * MIN;
        }
        assertEquals(FenceMachine.Action.REMOVE, m.tick(in(off, true, null, 1), t).action);
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.REMOVE, RootOutcome.soft("remove_failed"), t);
        assertEquals("remove_failed", d.reason);
        assertEquals("hard", d.failure);
        assertEquals(FenceMachine.Action.WAIT, m.tick(in(off, true, null, 1), t + 60 * MIN).action);
        assertTrue("the flag stays: the rules may still be loaded", m.persisted().rulesApplied);
        // a reboot clears the rules and the block
        assertEquals(FenceMachine.Action.NONE, m.tick(in(off, true, null, 2), t + 61 * MIN).action);
        assertFalse(m.persisted().rulesApplied);
    }

    @Test
    public void r4a_aGoodRemoveInBetweenResetsTheRemoveStreakAndAdbdAwayIsNotCounted() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        FenceSettings off = FenceSettings.parse("off", "su", null, null);
        long t = MIN;
        for (int i = 0; i < 5; i++) {
            m.tick(in(off, true, null, 1), t);
            m.onRootResult(FenceMachine.Action.REMOVE, RootOutcome.soft("adbd_away"), t, false);
            t += 5 * MIN;
        }
        assertEquals("soft", m.failure());
        assertEquals(FenceMachine.Action.REMOVE, m.tick(in(off, true, null, 1), t).action);
    }

    private static FenceMachine v6Unavailable() {
        FenceMachine m = new FenceMachine();
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(on("su"), null, 1, "on|A"), 0).action);
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.okV6Unavailable(), 0);
        assertState(FenceState.APPLIED, d);
        assertEquals("v6_unavailable", d.reason);
        assertNull(d.failure);
        return m;
    }

    @Test
    public void r4a_noV6TableIsAnInformationalReasonAndNotAFailure() {
        FenceMachine m = v6Unavailable();
        assertEquals(0, m.hardFailureBoots());
        assertTrue(m.fencePossible());
        FenceMachine.Decision post = m.onPostApply(c(R, R, A), 1);
        assertState(FenceState.APPLIED, post);
        assertEquals("v6_unavailable", post.reason);
    }

    @Test
    public void r4a_withNoV6TableTheV4CanariesAloneMakeItFencedAndNoRootIsAsked() {
        FenceMachine m = v6Unavailable();
        for (int i = 1; i <= 5; i++) {
            FenceMachine.Decision d = m.tick(inFp(on("su"), c(R, R, A), 1, "on|A"), i * MIN);
            assertEquals(FenceMachine.Action.NONE, d.action);
            assertState(FenceState.APPLIED, d);
        }
        assertTrue(m.fenced());
    }

    @Test
    public void r4a_withNoV6TableAV4HalfThatIsGoneStillAppliesAgain() {
        FenceMachine m = v6Unavailable();
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(on("su"), c(A, R, A), 1, "on|A"), 10 * MIN).action);
    }

    @Test
    public void r4a_theNoV6TableMemoryEndsWithTheBoot() {
        FenceMachine m = v6Unavailable();
        // boot 2: the first apply is asked again, and a v6 canary that accepts counts as a missing half again
        assertEquals(FenceMachine.Action.APPLY, m.tick(inFp(on("su"), c(R, R, A), 2, "on|A"), 20 * MIN).action);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.ok(), 20 * MIN);
        assertEquals(FenceMachine.Action.NONE, m.tick(inFp(on("su"), Canaries.allRefused(), 2, "on|A"), 21 * MIN).action);
        assertNull(m.reason());
    }

    @Test
    public void r4a_aV6FailureThatIsNotAMissingTableStaysHardAndCounts() {
        FenceMachine m = new FenceMachine();
        m.tick(inFp(on("su"), null, 1, "on|A"), 0);
        m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.hard("v6_failed"), 0);
        assertEquals("v6_failed", m.reason());
        assertEquals(1, m.hardFailureBoots());
    }

    @Test
    public void r4a_aFreshRefusalIsNeededForLocalLockedOutTheCallersFlagIsTheOnlyInput() {
        FenceMachine m = appliedWith(on("su"), 1, "on|A");
        m.tick(inFp(on("su"), Canaries.allRefused(), 1, "on|uid2"), MIN);
        // the 3-argument form means "not refused": a soft adbd_away only
        FenceMachine.Decision d = m.onRootResult(FenceMachine.Action.APPLY, RootOutcome.soft("adbd_away"), MIN);
        assertEquals("adbd_away", d.reason);
    }
}
