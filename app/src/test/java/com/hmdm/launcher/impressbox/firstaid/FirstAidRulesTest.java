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

package com.hmdm.launcher.impressbox.firstaid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import com.hmdm.launcher.impressbox.firstaid.FirstAidDecision.Kind;
import com.hmdm.launcher.impressbox.firstaid.FirstAidObservation.Process;

/** Every path of the two reflexes: off, observe, act, the caps, the two-minute rule, the allowed foreground. */
public class FirstAidRulesTest {

    private static final String PLAYER = "com.impressplayer";
    private static final String WONDERCAST = "com.hikvision.wondercast";

    private final List<Long> saved = new ArrayList<>();
    private long mono = 1_000_000;
    private long wall = 1_800_000_000_000L;

    private FirstAidRules rules() {
        return new FirstAidRules(new ActionStore() {
            @Override
            public long[] load() {
                long[] a = new long[saved.size()];
                for (int i = 0; i < a.length; i++) {
                    a[i] = saved.get(i);
                }
                return a;
            }

            @Override
            public void append(long wallMs) {
                saved.add(wallMs);
            }
        });
    }

    private static FirstAidConfig cfg(FirstAidMode mode) {
        return new FirstAidConfig(mode, 60_000, 300_000, true, new HashSet<>(Arrays.asList(WONDERCAST)));
    }

    private FirstAidDecision tick(FirstAidRules r, FirstAidConfig c, Process p, boolean healthy, Boolean front,
                                  String top, long advanceMs) {
        mono += advanceMs;
        wall += advanceMs;
        return r.tick(c, new FirstAidObservation(mono, wall, PLAYER, p, healthy, front, top));
    }

    private FirstAidDecision gone(FirstAidRules r, FirstAidConfig c, long advanceMs) {
        return tick(r, c, Process.GONE, false, null, null, advanceMs);
    }

    /** Ticks every 20 s until something is reported or the time is up. */
    private FirstAidDecision until(FirstAidRules r, FirstAidConfig c, Process p, boolean healthy, Boolean front,
                                   String top, long totalMs) {
        FirstAidDecision d = FirstAidDecision.NONE;
        for (long t = 0; t < totalMs; t += 20_000) {
            d = tick(r, c, p, healthy, front, top, 20_000);
            if (d.report()) {
                return d;
            }
        }
        return d;
    }

    // ---- off and nothing expected

    @Test
    public void offNeverDecidesAnything() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.OFF);
        assertEquals(Kind.NONE, until(r, c, Process.GONE, false, null, null, 3_600_000).kind);
        assertTrue(saved.isEmpty());
    }

    @Test
    public void offAcceptsNoObservation() {
        assertEquals(Kind.NONE, rulesOffWithNull().kind);
    }

    private FirstAidDecision rulesOffWithNull() {
        return rules().tick(cfg(FirstAidMode.OFF), null);
    }

    @Test
    public void noPlayerExpectedMeansNothingToDo() {
        FirstAidConfig c = new FirstAidConfig(FirstAidMode.ACT, 60_000, 300_000, false, null);
        assertEquals(Kind.NONE, until(rules(), c, Process.GONE, false, null, null, 3_600_000).kind);
    }

    @Test
    public void theDefaultModeIsOffAndATypoIsOff() {
        assertEquals(FirstAidMode.OFF, FirstAidMode.parse(null));
        assertEquals(FirstAidMode.OFF, FirstAidMode.parse(""));
        assertEquals(FirstAidMode.OFF, FirstAidMode.parse("actt"));
        assertEquals(FirstAidMode.OBSERVE, FirstAidMode.parse(" Observe "));
        assertEquals(FirstAidMode.ACT, FirstAidMode.parse("act"));
    }

    // ---- reflex 1: player gone

    @Test
    public void aGonePlayerIsLeftAloneForLessThanNSeconds() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.OBSERVE);
        assertEquals(Kind.NONE, gone(r, c, 0).kind);
        assertEquals(Kind.NONE, gone(r, c, 40_000).kind);
        assertEquals(Kind.NONE, gone(r, c, 19_000).kind);
    }

    @Test
    public void observeSaysWouldStartWithTheEvidenceAndDoesNotStoreIt() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.OBSERVE);
        gone(r, c, 0);
        FirstAidDecision d = gone(r, c, 60_000);
        assertEquals(Kind.WOULD_ACT, d.kind);
        assertEquals(FirstAidDecision.Reflex.PLAYER_GONE, d.reflex);
        assertEquals(FirstAidDecision.Action.START, d.action);
        assertEquals("wouldStart", d.decisionWire());
        assertEquals(60, d.conditionSec);
        assertEquals(0, d.restartsLastHour);
        assertNull(d.sinceLastActionSec);
        assertEquals(FirstAidMode.OBSERVE, d.mode);
        assertTrue("observe writes no history", saved.isEmpty());
    }

    @Test
    public void actStartsAndRemembersTheAction() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        gone(r, c, 0);
        FirstAidDecision d = gone(r, c, 60_000);
        assertEquals(Kind.ACT, d.kind);
        assertEquals("start", d.decisionWire());
        assertEquals(FirstAidDecision.Action.START, d.action);
        assertEquals(1, saved.size());
        assertEquals(1, r.actionsLastHour(wall));
    }

    @Test
    public void afterAnActionTheTimersStartAgain() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        gone(r, c, 0);
        assertEquals(Kind.ACT, gone(r, c, 60_000).kind);
        assertEquals("the next tick starts a new wait", Kind.NONE, gone(r, c, 20_000).kind);
        assertEquals(Kind.NONE, gone(r, c, 20_000).kind);
    }

    @Test
    public void anUnknownProcessListIsNoEvidenceOfAGonePlayer() {
        FirstAidRules r = rules();
        FirstAidDecision d = until(r, cfg(FirstAidMode.ACT), Process.UNKNOWN, false, null, null, 240_000);
        assertEquals("only the health reflex may fire, and not before 5 minutes", Kind.NONE, d.kind);
    }

    @Test
    public void aPlayerThatComesBackBeforeNSecondsResetsTheWait() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        gone(r, c, 0);
        gone(r, c, 40_000);
        assertEquals(Kind.NONE, tick(r, c, Process.PRESENT, true, true, PLAYER, 10_000).kind);
        gone(r, c, 10_000);
        assertEquals("the 60 s start again", Kind.NONE, gone(r, c, 40_000).kind);
        assertEquals(Kind.ACT, gone(r, c, 25_000).kind);
    }

    // ---- reflex 1: not in front, allowed foreground, health first

    @Test
    public void healthFirst_aHealthyPlayerBehindAnotherAppIsLeftAlone() {
        FirstAidDecision d = until(rules(), cfg(FirstAidMode.ACT), Process.PRESENT, true, false, "com.some.app", 3_600_000);
        assertEquals(Kind.NONE, d.kind);
    }

    @Test
    public void anUnhealthyPlayerBehindAnUnknownAppIsStartedAfterN() {
        FirstAidRules r = rules();
        FirstAidDecision d = until(r, cfg(FirstAidMode.ACT), Process.PRESENT, false, false, "com.some.app", 120_000);
        assertEquals(Kind.ACT, d.kind);
        assertEquals(FirstAidDecision.Reflex.NOT_IN_FRONT, d.reflex);
        assertEquals(FirstAidDecision.Action.START, d.action);
        assertEquals("com.some.app", d.foregroundPackage);
    }

    @Test
    public void anAllowedForegroundPackageDoesNotCountAsBehind() {
        FirstAidRules r = rules();
        // health silent but the process is there and WonderCast is in front on purpose: only the health reflex, after M
        FirstAidDecision d = until(r, cfg(FirstAidMode.ACT), Process.PRESENT, false, false, WONDERCAST, 280_000);
        assertEquals(Kind.NONE, d.kind);
        d = until(r, cfg(FirstAidMode.ACT), Process.PRESENT, false, false, WONDERCAST, 60_000);
        assertEquals(FirstAidDecision.Reflex.HEALTH_SILENT, d.reflex);
    }

    @Test
    public void anUnknownForegroundIsNoEvidence() {
        FirstAidDecision d = until(rules(), cfg(FirstAidMode.ACT), Process.PRESENT, false, null, null, 280_000);
        assertEquals(Kind.NONE, d.kind);
    }

    @Test
    public void aPlayerInFrontButSilentIsNotCalledBehind() {
        FirstAidDecision d = until(rules(), cfg(FirstAidMode.ACT), Process.PRESENT, false, true, PLAYER, 280_000);
        assertEquals(Kind.NONE, d.kind);
    }

    // ---- reflex 2: health silent

    @Test
    public void healthSilentForMMinutesRestarts() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        assertEquals(Kind.NONE, until(r, c, Process.PRESENT, false, true, PLAYER, 280_000).kind);
        FirstAidDecision d = until(r, c, Process.PRESENT, false, true, PLAYER, 40_000);
        assertEquals(Kind.ACT, d.kind);
        assertEquals(FirstAidDecision.Reflex.HEALTH_SILENT, d.reflex);
        assertEquals(FirstAidDecision.Action.RESTART, d.action);
        assertEquals("restart", d.decisionWire());
        assertTrue(d.conditionSec >= 300);
    }

    @Test
    public void observeSaysWouldRestartForTheHealthReflex() {
        FirstAidDecision d = until(rules(), cfg(FirstAidMode.OBSERVE), Process.PRESENT, false, true, PLAYER, 400_000);
        assertEquals(Kind.WOULD_ACT, d.kind);
        assertEquals("wouldRestart", d.decisionWire());
    }

    @Test
    public void aGoneProcessBelongsToReflexOneEvenAfterMMinutes() {
        FirstAidRules r = rules();
        FirstAidDecision d = until(r, cfg(FirstAidMode.OBSERVE), Process.GONE, false, null, null, 400_000);
        assertEquals(FirstAidDecision.Reflex.PLAYER_GONE, d.reflex);
        assertEquals(FirstAidDecision.Action.START, d.action);
    }

    @Test
    public void healthAnsweringAgainEndsTheSilence() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        until(r, c, Process.PRESENT, false, true, PLAYER, 240_000);
        tick(r, c, Process.PRESENT, true, true, PLAYER, 20_000);
        assertEquals(Kind.NONE, until(r, c, Process.PRESENT, false, true, PLAYER, 240_000).kind);
    }

    // ---- caps and the two-minute rule

    private void makeActions(FirstAidRules r, FirstAidConfig c, int n) {
        for (int i = 0; i < n; i++) {
            FirstAidDecision d = until(r, c, Process.GONE, false, null, null, 200_000);
            assertEquals("action " + (i + 1), Kind.ACT, d.kind);
            // the player came up and ran for 3 minutes, then died again
            for (int k = 0; k < 9; k++) {
                tick(r, c, Process.PRESENT, true, true, PLAYER, 20_000);
            }
        }
    }

    @Test
    public void theFourthActionInAnHourIsStoppedAndReportedOnce() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        makeActions(r, c, 3);
        assertEquals(3, saved.size());
        FirstAidDecision d = until(r, c, Process.GONE, false, null, null, 200_000);
        assertEquals(Kind.SKIPPED_CAP, d.kind);
        assertEquals("skippedCap", d.decisionWire());
        assertEquals(3, d.restartsLastHour);
        assertEquals(3, d.capPerHour);
        assertEquals("not done, so not remembered", 3, saved.size());
        assertEquals("reported once, not every 20 s", Kind.NONE, until(r, c, Process.GONE, false, null, null, 600_000).kind);
    }

    @Test
    public void theCapIsReportedAgainAfterHalfAnHourAndLiftsAfterTheHour() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        makeActions(r, c, 3);
        assertEquals(Kind.SKIPPED_CAP, until(r, c, Process.GONE, false, null, null, 200_000).kind);
        FirstAidDecision d = until(r, c, Process.GONE, false, null, null, FirstAidRules.SKIP_REPORT_EVERY_MS + 40_000);
        assertEquals("reported again", Kind.SKIPPED_CAP, d.kind);
        d = until(r, c, Process.GONE, false, null, null, 2_400_000);
        assertEquals("the oldest action is more than an hour old", Kind.ACT, d.kind);
    }

    @Test
    public void observeCountsItsOwnWouldActionsAgainstTheCap() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.OBSERVE);
        for (int i = 0; i < 3; i++) {
            assertEquals(Kind.WOULD_ACT, until(r, c, Process.GONE, false, null, null, 200_000).kind);
            for (int k = 0; k < 9; k++) {
                tick(r, c, Process.PRESENT, true, true, PLAYER, 20_000);
            }
        }
        assertEquals(Kind.SKIPPED_CAP, until(r, c, Process.GONE, false, null, null, 200_000).kind);
        assertTrue(saved.isEmpty());
    }

    @Test
    public void twoMinutesMustPassBetweenActions() {
        FirstAidRules r = rules();
        // N is 30 s here, so the condition is due again 30 s after an action, long before 2 minutes
        FirstAidConfig c = new FirstAidConfig(FirstAidMode.ACT, 30_000, 300_000, true, null);
        gone(r, c, 0);
        assertEquals(Kind.ACT, gone(r, c, 30_000).kind);
        gone(r, c, 10_000);
        FirstAidDecision d = gone(r, c, 30_000);
        assertEquals(Kind.SKIPPED_COOLDOWN, d.kind);
        assertEquals("skippedCooldown", d.decisionWire());
        assertEquals(Long.valueOf(40), d.sinceLastActionSec);
        assertEquals("reported once", Kind.NONE, gone(r, c, 20_000).kind);
        // 2 minutes after the action it goes
        FirstAidDecision later = until(r, c, Process.GONE, false, null, null, 60_000);
        assertEquals(Kind.ACT, later.kind);
        assertEquals(2, saved.size());
    }

    @Test
    public void theHistoryOfTheStoreCountsAfterALauncherRestart() {
        saved.add(wall - 60_000);
        saved.add(wall - 1_000_000);
        saved.add(wall - 2_000_000);
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        FirstAidDecision d = until(r, c, Process.GONE, false, null, null, 200_000);
        assertEquals(Kind.SKIPPED_CAP, d.kind);
        assertEquals(3, d.restartsLastHour);
    }

    @Test
    public void aRecentActionOfTheStoreHoldsTheNextOneBack() {
        saved.add(wall - 20_000);
        FirstAidRules r = rules();
        FirstAidDecision d = until(r, cfg(FirstAidMode.ACT), Process.GONE, false, null, null, 70_000);
        assertEquals(Kind.SKIPPED_COOLDOWN, d.kind);
        assertEquals(1, d.restartsLastHour);
    }

    @Test
    public void anEntryFromTheFutureIsNotCounted() {
        saved.add(wall + 10_000_000);
        FirstAidRules r = rules();
        assertEquals(Kind.ACT, until(r, cfg(FirstAidMode.ACT), Process.GONE, false, null, null, 200_000).kind);
    }

    @Test
    public void changingTheModeStartsClean() {
        FirstAidRules r = rules();
        FirstAidConfig observe = cfg(FirstAidMode.OBSERVE);
        assertEquals(Kind.WOULD_ACT, until(r, observe, Process.GONE, false, null, null, 200_000).kind);
        FirstAidConfig act = cfg(FirstAidMode.ACT);
        gone(r, act, 0);
        FirstAidDecision d = gone(r, act, 60_000);
        assertEquals("the would-action of observe is not held against act", Kind.ACT, d.kind);
        assertEquals(0, d.restartsLastHour);
    }

    @Test
    public void switchingOffForgetsTheWaiting() {
        FirstAidRules r = rules();
        FirstAidConfig act = cfg(FirstAidMode.ACT);
        gone(r, act, 0);
        gone(r, act, 50_000);
        r.tick(cfg(FirstAidMode.OFF), null);
        gone(r, act, 10_000);
        assertEquals(Kind.NONE, gone(r, act, 30_000).kind);
    }

    // ---- settings

    @Test
    public void settingsAreClampedAndFallBackToDefaults() {
        FirstAidConfig c = FirstAidConfig.fromSettings("act", "5", "1000", "a.b, c.d;e.f", true);
        assertEquals(30_000, c.startAfterMs);
        assertEquals(3_600_000, c.healthSilentMs);
        assertEquals(new HashSet<>(Arrays.asList("a.b", "c.d", "e.f")), c.allowedForeground);
        FirstAidConfig d = FirstAidConfig.fromSettings(null, "x", null, null, true);
        assertEquals(FirstAidMode.OFF, d.mode);
        assertEquals(60_000, d.startAfterMs);
        assertEquals(300_000, d.healthSilentMs);
        assertTrue(d.allowedForeground.isEmpty());
        assertEquals(3, FirstAidConfig.CAP_PER_HOUR);
        assertEquals(120_000, FirstAidConfig.MIN_BETWEEN_ACTIONS_MS);
    }
}
