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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.firstaid.FirstAidDecision.Kind;
import com.hmdm.launcher.impressbox.firstaid.FirstAidObservation.Process;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The pauses (never fight a person), the health-port arming and the busy rule of FirstAidRules. */
public class FirstAidGuardsTest {

    private static final String PLAYER = "com.impressplayer";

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
        return new FirstAidConfig(mode, 60_000, 300_000, true, Collections.<String>emptySet());
    }

    private static FirstAidSnapshot snap(boolean kiosk, boolean adb, boolean admin, boolean display, Long operatorAgo,
                                         boolean armed, boolean busy) {
        return new FirstAidSnapshot(kiosk, adb, admin, display, operatorAgo, armed, busy);
    }

    private static final FirstAidSnapshot FREE = FirstAidSnapshot.unrestricted();

    private FirstAidDecision tick(FirstAidRules r, FirstAidConfig c, FirstAidSnapshot s, Process p, boolean healthy,
                                  Boolean front, String top, long advanceMs) {
        mono += advanceMs;
        wall += advanceMs;
        return r.tick(c, new FirstAidObservation(mono, wall, PLAYER, p, healthy, front, top), s);
    }

    /** Ticks every 20 s for totalMs; returns every decision that is not NONE. */
    private List<FirstAidDecision> run(FirstAidRules r, FirstAidConfig c, FirstAidSnapshot s, Process p, boolean healthy,
                                       Boolean front, String top, long totalMs) {
        List<FirstAidDecision> out = new ArrayList<>();
        for (long t = 0; t < totalMs; t += 20_000) {
            FirstAidDecision d = tick(r, c, s, p, healthy, front, top, 20_000);
            if (d.kind != Kind.NONE) {
                out.add(d);
            }
        }
        return out;
    }

    private void assertPausedOnce(FirstAidSnapshot s, String reason) {
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, cfg(FirstAidMode.ACT), s, Process.GONE, false, null, null, 600_000);
        assertEquals(reason, 1, ds.size());
        assertEquals(Kind.PAUSED, ds.get(0).kind);
        assertEquals(reason, ds.get(0).reason);
        assertEquals("paused", ds.get(0).decisionWire());
        assertEquals(0, r.actionsLastHour(wall));
        assertTrue(saved.isEmpty());
    }

    @Test
    public void everyPauseStopsTheReflexAndSaysWhy() {
        assertPausedOnce(snap(false, false, false, true, null, true, false), "kioskNotRequired");
        assertPausedOnce(snap(true, true, false, true, null, true, false), "adbSession");
        assertPausedOnce(snap(true, false, true, true, null, true, false), "adminScreen");
        assertPausedOnce(snap(true, false, false, false, null, true, false), "displayOff");
        assertPausedOnce(snap(true, false, false, true, 5 * 60_000L, true, false), "operatorCommand");
    }

    @Test
    public void anOperatorCommandPausesForTenMinutesOnly() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        assertEquals("operatorCommand", tick(r, c, snap(true, false, false, true, 9 * 60_000L + 59_000L, true, false),
                Process.GONE, false, null, null, 20_000).reason);
        // at ten minutes the pause is over, and the timer starts from zero
        assertEquals(Kind.NONE, tick(r, c, snap(true, false, false, true, 10 * 60_000L, true, false), Process.GONE, false,
                null, null, 20_000).kind);
    }

    @Test
    public void aPauseResetsTheTimersSoTheWaitStartsAgainAfterIt() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        // 40 s gone, then a technician opens an admin screen for a while, then it is over
        assertEquals(Kind.NONE, tick(r, c, FREE, Process.GONE, false, null, null, 20_000).kind);
        assertEquals(Kind.NONE, tick(r, c, FREE, Process.GONE, false, null, null, 20_000).kind);
        assertEquals(Kind.PAUSED, tick(r, c, snap(true, false, true, true, null, true, false), Process.GONE, false, null,
                null, 20_000).kind);
        for (int i = 0; i < 10; i++) {
            tick(r, c, snap(true, false, true, true, null, true, false), Process.GONE, false, null, null, 20_000);
        }
        // the 40 s from before do not count: 20 s and 40 s after the pause nothing happens, at 60 s it acts
        assertEquals(Kind.NONE, tick(r, c, FREE, Process.GONE, false, null, null, 20_000).kind);
        assertEquals(Kind.NONE, tick(r, c, FREE, Process.GONE, false, null, null, 20_000).kind);
        assertEquals(Kind.NONE, tick(r, c, FREE, Process.GONE, false, null, null, 20_000).kind);
        assertEquals(Kind.ACT, tick(r, c, FREE, Process.GONE, false, null, null, 20_000).kind);
    }

    @Test
    public void aPauseIsReportedAgainOnlyEveryThirtyMinutes() {
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, cfg(FirstAidMode.OBSERVE), snap(true, false, false, false, null, true, false),
                Process.GONE, false, null, null, 65 * 60_000L);
        assertEquals(3, ds.size()); // at 20 s, 30 min later, 60 min later
    }

    @Test
    public void aPauseIsReportedInObserveModeToo() {
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, cfg(FirstAidMode.OBSERVE), snap(true, true, false, true, null, true, false),
                Process.GONE, false, null, null, 120_000);
        assertEquals(1, ds.size());
        assertEquals(FirstAidMode.OBSERVE, ds.get(0).mode);
    }

    @Test
    public void aSilentUnarmedPlayerGetsOneNoHealthPortDecisionAndNoAction() {
        FirstAidSnapshot unarmed = snap(true, false, false, true, null, false, false);
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, cfg(FirstAidMode.ACT), unarmed, Process.PRESENT, false, null, null, 1_800_000L);
        assertEquals(1, ds.size());
        assertEquals(Kind.NO_HEALTH_PORT, ds.get(0).kind);
        assertEquals("noHealthPort", ds.get(0).decisionWire());
        assertEquals(0, r.actionsLastHour(wall));
        assertTrue(saved.isEmpty());
    }

    @Test
    public void behindAnotherAppDoesNotCountWhileUnarmed() {
        FirstAidSnapshot unarmed = snap(true, false, false, true, null, false, false);
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, cfg(FirstAidMode.ACT), unarmed, Process.PRESENT, false, Boolean.FALSE,
                "com.other.app", 1_800_000L);
        assertEquals(1, ds.size());
        assertEquals(Kind.NO_HEALTH_PORT, ds.get(0).kind);
        assertTrue(saved.isEmpty());
    }

    @Test
    public void aGonePlayerIsStillStartedWhileUnarmed() {
        FirstAidSnapshot unarmed = snap(true, false, false, true, null, false, false);
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, cfg(FirstAidMode.ACT), unarmed, Process.GONE, false, null, null, 120_000);
        assertEquals(1, ds.size());
        assertEquals(Kind.ACT, ds.get(0).kind);
        assertEquals(FirstAidDecision.Reflex.PLAYER_GONE, ds.get(0).reflex);
    }

    @Test
    public void armedThePlayerGetsTheHealthReflexAsBefore() {
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, cfg(FirstAidMode.ACT), FREE, Process.PRESENT, false, null, null, 400_000);
        assertEquals(1, ds.size());
        assertEquals(FirstAidDecision.Reflex.HEALTH_SILENT, ds.get(0).reflex);
        assertEquals(FirstAidDecision.Action.RESTART, ds.get(0).action);
    }

    @Test
    public void aHealthyAnswerArmsTheSameTick() {
        // the flag is written while observing; a snapshot taken before that still says "unarmed", the answer itself decides
        FirstAidRules r = rules();
        FirstAidSnapshot unarmed = snap(true, false, false, true, null, false, false);
        assertEquals(Kind.NONE, tick(r, cfg(FirstAidMode.ACT), unarmed, Process.PRESENT, true, null, null, 20_000).kind);
        assertEquals(Kind.NONE, tick(r, cfg(FirstAidMode.ACT), unarmed, Process.PRESENT, true, Boolean.FALSE, "x.y", 20_000).kind);
    }

    @Test
    public void aBusyActionIsSkippedBeforeItIsCounted() {
        FirstAidRules r = rules();
        FirstAidConfig c = cfg(FirstAidMode.ACT);
        FirstAidSnapshot busy = snap(true, false, false, true, null, true, true);
        List<FirstAidDecision> ds = run(r, c, busy, Process.GONE, false, null, null, 120_000);
        assertEquals(1, ds.size());
        assertEquals(Kind.SKIPPED_BUSY, ds.get(0).kind);
        assertEquals("skippedBusy", ds.get(0).decisionWire());
        assertEquals(0, r.actionsLastHour(wall));
        assertTrue(saved.isEmpty());
        // when the first command is done the next tick acts and only then counts
        FirstAidDecision d = tick(r, c, FREE, Process.GONE, false, null, null, 20_000);
        assertEquals(Kind.ACT, d.kind);
        assertEquals(1, r.actionsLastHour(wall));
    }

    @Test
    public void busyMeansNothingInObserveMode() {
        FirstAidRules r = rules();
        FirstAidSnapshot busy = snap(true, false, false, true, null, true, true);
        List<FirstAidDecision> ds = run(r, cfg(FirstAidMode.OBSERVE), busy, Process.GONE, false, null, null, 120_000);
        assertEquals(Kind.WOULD_ACT, ds.get(0).kind);
    }

    @Test
    public void thePauseReasonOrderIsStable() {
        assertNull(FREE.pauseReason(OPERATOR));
        assertEquals("kioskNotRequired", snap(false, true, true, false, 0L, true, false).pauseReason(OPERATOR));
        assertEquals("adbSession", snap(true, true, true, false, 0L, true, false).pauseReason(OPERATOR));
        assertEquals("adminScreen", snap(true, false, true, false, 0L, true, false).pauseReason(OPERATOR));
        assertEquals("displayOff", snap(true, false, false, false, 0L, true, false).pauseReason(OPERATOR));
    }

    // ---- kiosk mode off by the configuration, first_aid_without_kiosk = start

    private static FirstAidConfig noKioskCfg(FirstAidMode mode) {
        return new FirstAidConfig(mode, 60_000, 300_000, true, Collections.<String>emptySet(), true);
    }

    private static FirstAidSnapshot noKiosk(boolean armed, boolean otherApp) {
        return new FirstAidSnapshot(false, false, false, true, null, armed, false, true, otherApp);
    }

    @Test
    public void withoutTheSettingABoxWithoutKioskStaysPaused() {
        assertPausedOnce(noKiosk(true, false), "kioskNotRequired");
    }

    @Test
    public void aSuspendedKioskStaysPausedWithTheSetting() {
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, noKioskCfg(FirstAidMode.ACT), snap(false, false, false, true, null, true, false),
                Process.GONE, false, null, null, 600_000);
        assertEquals(1, ds.size());
        assertEquals("kioskNotRequired", ds.get(0).reason);
        assertTrue(saved.isEmpty());
    }

    @Test
    public void withoutKioskAGonePlayerIsStarted() {
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, noKioskCfg(FirstAidMode.ACT), noKiosk(false, false), Process.GONE, false, null,
                null, 120_000);
        assertEquals(1, ds.size());
        assertEquals(Kind.ACT, ds.get(0).kind);
        assertEquals(FirstAidDecision.Reflex.PLAYER_GONE, ds.get(0).reflex);
        assertEquals(FirstAidDecision.Action.START, ds.get(0).action);
    }

    @Test
    public void withoutKioskASilentPlayerOfUnknownStateIsStartedNotRestarted() {
        FirstAidRules r = rules();
        FirstAidConfig c = noKioskCfg(FirstAidMode.ACT);
        assertTrue(run(r, c, noKiosk(true, false), Process.UNKNOWN, false, null, null, 300_000).isEmpty());
        FirstAidDecision d = tick(r, c, noKiosk(true, false), Process.UNKNOWN, false, null, null, 20_000);
        assertEquals(Kind.ACT, d.kind);
        assertEquals(FirstAidDecision.Reflex.HEALTH_SILENT, d.reflex);
        assertEquals(FirstAidDecision.Action.START, d.action);
        assertEquals("startPlayer", d.action.command);
    }

    @Test
    public void withoutKioskALivePlayerIsLeftAlone() {
        FirstAidRules r = rules();
        FirstAidConfig c = noKioskCfg(FirstAidMode.ACT);
        // the process is there but silent; and healthy behind another app
        assertTrue(run(r, c, noKiosk(true, false), Process.PRESENT, false, Boolean.FALSE, null, 1_800_000L).isEmpty());
        assertTrue(run(r, c, noKiosk(true, false), Process.UNKNOWN, true, Boolean.FALSE, "x.y", 1_800_000L).isEmpty());
        assertTrue(saved.isEmpty());
    }

    @Test
    public void withoutKioskAnotherAppInFrontPauses() {
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, noKioskCfg(FirstAidMode.ACT), noKiosk(true, true), Process.GONE, false,
                Boolean.FALSE, "x.y", 600_000);
        assertEquals(1, ds.size());
        assertEquals("otherApp", ds.get(0).reason);
        assertTrue(saved.isEmpty());
    }

    @Test
    public void withoutKioskAPlayerWithoutHealthPortIsReportedOnly() {
        FirstAidRules r = rules();
        List<FirstAidDecision> ds = run(r, noKioskCfg(FirstAidMode.ACT), noKiosk(false, false), Process.UNKNOWN, false, null,
                null, 1_800_000L);
        assertEquals(1, ds.size());
        assertEquals(Kind.NO_HEALTH_PORT, ds.get(0).kind);
        assertTrue(saved.isEmpty());
    }

    @Test
    public void withoutKioskTheHourlyCapHolds() {
        FirstAidRules r = rules();
        run(r, noKioskCfg(FirstAidMode.ACT), noKiosk(true, false), Process.GONE, false, null, null, 50 * 60_000L);
        assertEquals(FirstAidConfig.CAP_PER_HOUR, saved.size());
    }

    @Test
    public void onlyTheWordStartTurnsItOn() {
        assertTrue(FirstAidConfig.fromSettings("act", null, null, null, true, " Start ").withoutKiosk);
        for (String s : new String[] {null, "", "off", "true", "1", "restart"}) {
            assertFalse(String.valueOf(s), FirstAidConfig.fromSettings("act", null, null, null, true, s).withoutKiosk);
        }
    }

    private static final long OPERATOR = FirstAidRules.OPERATOR_GRACE_MS;
}
