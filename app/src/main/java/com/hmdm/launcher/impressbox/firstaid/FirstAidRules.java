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

import com.hmdm.launcher.impressbox.command.player.PlaybackTracker;
import com.hmdm.launcher.impressbox.command.player.RebootGate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The two first-aid reflexes of PLAN D6, as a pure decision (no Android, no clock of its own, no I/O except the
 * {@link ActionStore}). One call per tick. No rules engine: two fixed reflexes, hard caps compiled in.
 * <ol>
 * <li>The player process is gone, or the player is behind another package while the configuration expects it in front,
 * for {@code startAfterMs}: {@code startPlayer}. Health comes first: while the health port answers this reflex never
 * fires, so a player that is alive behind Hikvision WonderCast (or any allowed package) is left alone.</li>
 * <li>The health port has been silent for {@code healthSilentMs} while the process is not known to be gone:
 * {@code restartPlayer} (the command picks force-stop or hide itself). A gone process belongs to reflex 1.</li>
 * </ol>
 * Caps: at most {@link FirstAidConfig#CAP_PER_HOUR} actions (start and restart together) in any 60 minutes, then it
 * stops and reports; at least {@link FirstAidConfig#MIN_BETWEEN_ACTIONS_MS} between two actions, and the playback rule of
 * the reboot command ({@link RebootGate}) on top, so the player's safe mode (it counts quick restarts) is not triggered.
 * After every action (or would-action in observe mode) both timers start again. No reboot, ever.
 * Two guards come before the reflexes (see {@link FirstAidSnapshot}). First aid never fights a person: while kiosk mode is
 * not required (also while it is suspended on purpose), an ADB session is open, an admin screen of the launcher is in front,
 * the display is off, or for {@link #OPERATOR_GRACE_MS} after an operator startPlayer / restartPlayer / exec, both timers
 * are reset and only a {@code paused} decision (with the reason) is reported. And a silent health port proves nothing until
 * it has answered once for this package and versionCode: before that only the "player process is gone" part of reflex 1
 * works, and one {@code noHealthPort} decision is reported instead of the "behind" and "silent" reflexes.
 * Where the configuration has kiosk mode off, first aid works only with {@code first_aid_without_kiosk = start}, and then it
 * only starts a player that is dead ({@link #tickWithoutKiosk}): never a restart, and being behind another app is no reason.
 * In observe mode the actions are only counted in memory, so caps and timing behave as they would in act mode; only
 * act mode writes the {@link ActionStore}.
 */
public final class FirstAidRules {

    /** A skipped decision of the same kind is reported again no sooner than this (the cause stays, the event must not). */
    public static final long SKIP_REPORT_EVERY_MS = 30 * 60_000L;

    /** First aid stays quiet this long after an operator command. */
    public static final long OPERATOR_GRACE_MS = com.hmdm.launcher.impressbox.OperatorActivity.GRACE_MS;

    private final ActionStore store;
    private final PlaybackTracker playback = new PlaybackTracker();
    private final List<Long> actions = new ArrayList<>();
    private FirstAidMode lastMode;
    private long lastActionMono = -1;
    private long c1Since = -1;
    private FirstAidDecision.Reflex c1Reflex;
    private long c2Since = -1;
    private long lastCapReportMono = -1;
    private long lastCooldownReportMono = -1;
    private long lastBusyReportMono = -1;
    private long lastNoHealthReportMono = -1;
    private final Map<String, Long> lastPauseReportMono = new HashMap<>();
    private int counter;

    public FirstAidRules(ActionStore store) {
        this.store = store;
    }

    /** Actions done in the 60 minutes before {@code wallMs} (an entry in the future, from a clock that stepped back, does not count). */
    public synchronized int actionsLastHour(long wallMs) {
        int n = 0;
        for (long a : actions) {
            if (a <= wallMs && wallMs - a < FirstAidConfig.HOUR_MS) {
                n++;
            }
        }
        return n;
    }

    public synchronized FirstAidDecision tick(FirstAidConfig cfg, FirstAidObservation obs) {
        return tick(cfg, obs, FirstAidSnapshot.unrestricted());
    }

    public synchronized FirstAidDecision tick(FirstAidConfig cfg, FirstAidObservation obs, FirstAidSnapshot snap) {
        if (cfg.mode != lastMode) {
            // a new mode starts clean: the real actions of the store, nothing virtual, no running timers
            lastMode = cfg.mode;
            actions.clear();
            for (long a : store.load()) {
                actions.add(a);
            }
            lastActionMono = -1;
            resetTimers();
        }
        if (cfg.mode == FirstAidMode.OFF || !cfg.playerExpected) {
            resetTimers();
            return FirstAidDecision.NONE;
        }
        String pause = snap.pauseReason(OPERATOR_GRACE_MS, cfg.withoutKiosk);
        if (pause != null) {
            resetTimers();
            Long last = lastPauseReportMono.get(pause);
            if (!due(last == null ? -1 : last, obs.monoMs)) {
                return FirstAidDecision.NONE;
            }
            lastPauseReportMono.put(pause, obs.monoMs);
            return special(FirstAidDecision.Kind.PAUSED, cfg, obs, pause);
        }
        if (!snap.kioskRequired) {
            return tickWithoutKiosk(cfg, obs, snap);
        }
        boolean behind = behindForeground(cfg, obs);
        playback.sample(obs.monoMs, obs.healthy && !behind);
        if (obs.healthy) {
            resetTimers();
            return FirstAidDecision.NONE;
        }
        boolean gone = obs.process == FirstAidObservation.Process.GONE;
        if (!gone && !snap.healthPortSeen) {
            // the port never answered for this version: silence and "behind" prove nothing (a player without /status)
            resetTimers();
            if (!due(lastNoHealthReportMono, obs.monoMs)) {
                return FirstAidDecision.NONE;
            }
            lastNoHealthReportMono = obs.monoMs;
            return special(FirstAidDecision.Kind.NO_HEALTH_PORT, cfg, obs, null);
        }
        if (!snap.healthPortSeen) {
            behind = false; // only the gone part of reflex 1 is armed
        }
        if (gone || behind) {
            if (c1Since < 0) {
                c1Since = obs.monoMs;
            }
            c1Reflex = gone ? FirstAidDecision.Reflex.PLAYER_GONE : FirstAidDecision.Reflex.NOT_IN_FRONT;
        } else {
            c1Since = -1;
        }
        if (!gone) {
            if (c2Since < 0) {
                c2Since = obs.monoMs;
            }
        } else {
            c2Since = -1;
        }
        FirstAidDecision.Reflex reflex;
        FirstAidDecision.Action action;
        long sinceMs;
        if (c1Since >= 0 && obs.monoMs - c1Since >= cfg.startAfterMs) {
            reflex = c1Reflex;
            action = FirstAidDecision.Action.START;
            sinceMs = obs.monoMs - c1Since;
        } else if (c2Since >= 0 && obs.monoMs - c2Since >= cfg.healthSilentMs) {
            reflex = FirstAidDecision.Reflex.HEALTH_SILENT;
            action = FirstAidDecision.Action.RESTART;
            sinceMs = obs.monoMs - c2Since;
        } else {
            return FirstAidDecision.NONE;
        }
        return decide(cfg, obs, snap, reflex, action, sinceMs);
    }

    /**
     * Kiosk mode off by the configuration: other apps may be in front on purpose, so only a dead player counts, and the only
     * action is a start, which does no harm to a player that is alive after all. Dead means: the process is known to be gone
     * for {@code startAfterMs}, or the launcher cannot see other processes (the usual case without a shell) and the health
     * port, which answered before for this version, has been silent for {@code healthSilentMs}. A process known to be there
     * is left alone.
     */
    private FirstAidDecision tickWithoutKiosk(FirstAidConfig cfg, FirstAidObservation obs, FirstAidSnapshot snap) {
        playback.sample(obs.monoMs, obs.healthy);
        if (obs.healthy || obs.process == FirstAidObservation.Process.PRESENT) {
            resetTimers();
            return FirstAidDecision.NONE;
        }
        if (obs.process == FirstAidObservation.Process.GONE) {
            c2Since = -1;
            if (c1Since < 0) {
                c1Since = obs.monoMs;
            }
            long goneMs = obs.monoMs - c1Since;
            return goneMs < cfg.startAfterMs ? FirstAidDecision.NONE : decide(cfg, obs, snap,
                    FirstAidDecision.Reflex.PLAYER_GONE, FirstAidDecision.Action.START, goneMs);
        }
        c1Since = -1;
        if (!snap.healthPortSeen) {
            resetTimers();
            if (!due(lastNoHealthReportMono, obs.monoMs)) {
                return FirstAidDecision.NONE;
            }
            lastNoHealthReportMono = obs.monoMs;
            return special(FirstAidDecision.Kind.NO_HEALTH_PORT, cfg, obs, null);
        }
        if (c2Since < 0) {
            c2Since = obs.monoMs;
        }
        long silentMs = obs.monoMs - c2Since;
        return silentMs < cfg.healthSilentMs ? FirstAidDecision.NONE : decide(cfg, obs, snap,
                FirstAidDecision.Reflex.HEALTH_SILENT, FirstAidDecision.Action.START, silentMs);
    }

    private FirstAidDecision special(FirstAidDecision.Kind kind, FirstAidConfig cfg, FirstAidObservation obs, String reason) {
        String id = "fa-" + Long.toString(obs.wallMs / 1000, 36) + "-" + (++counter);
        return new FirstAidDecision(kind, null, null, cfg.mode, id, 0, actionsLastHour(obs.wallMs),
                FirstAidConfig.CAP_PER_HOUR, sinceLastActionSec(obs.wallMs), obs.topPackage, obs.healthy, reason);
    }

    private FirstAidDecision decide(FirstAidConfig cfg, FirstAidObservation obs, FirstAidSnapshot snap,
                                    FirstAidDecision.Reflex reflex, FirstAidDecision.Action action, long sinceMs) {
        int lastHour = actionsLastHour(obs.wallMs);
        Long sinceLast = sinceLastActionSec(obs.wallMs);
        long conditionSec = sinceMs / 1000;
        if (lastHour >= FirstAidConfig.CAP_PER_HOUR) {
            if (!due(lastCapReportMono, obs.monoMs)) {
                return FirstAidDecision.NONE;
            }
            lastCapReportMono = obs.monoMs;
            return build(FirstAidDecision.Kind.SKIPPED_CAP, reflex, action, cfg, obs, conditionSec, lastHour, sinceLast);
        }
        if (tooSoon(obs)) {
            if (!due(lastCooldownReportMono, obs.monoMs)) {
                return FirstAidDecision.NONE;
            }
            lastCooldownReportMono = obs.monoMs;
            return build(FirstAidDecision.Kind.SKIPPED_COOLDOWN, reflex, action, cfg, obs, conditionSec, lastHour, sinceLast);
        }
        if (cfg.mode == FirstAidMode.ACT && snap.actionBusy) {
            // decided before anything is counted: the earlier command still runs, this one would be dropped
            if (!due(lastBusyReportMono, obs.monoMs)) {
                return FirstAidDecision.NONE;
            }
            lastBusyReportMono = obs.monoMs;
            return build(FirstAidDecision.Kind.SKIPPED_BUSY, reflex, action, cfg, obs, conditionSec, lastHour, sinceLast);
        }
        actions.add(obs.wallMs);
        if (cfg.mode == FirstAidMode.ACT) {
            store.append(obs.wallMs);
        }
        lastActionMono = obs.monoMs;
        lastCapReportMono = -1;
        lastCooldownReportMono = -1;
        resetTimers();
        return build(cfg.mode == FirstAidMode.ACT ? FirstAidDecision.Kind.ACT : FirstAidDecision.Kind.WOULD_ACT, reflex,
                action, cfg, obs, conditionSec, lastHour, sinceLast);
    }

    // The same two numbers as the restart command: two minutes since the last start, and the reboot gate for a player that plays
    private boolean tooSoon(FirstAidObservation obs) {
        if (lastActionMono >= 0 && obs.monoMs - lastActionMono < FirstAidConfig.MIN_BETWEEN_ACTIONS_MS) {
            return true;
        }
        Long wall = sinceLastActionSec(obs.wallMs);
        if (wall != null && wall * 1000 < FirstAidConfig.MIN_BETWEEN_ACTIONS_MS) {
            return true;
        }
        return !RebootGate.check(playback.running(), playback.playbackMs(obs.monoMs), false).go();
    }

    private Long sinceLastActionSec(long wallMs) {
        long last = -1;
        for (long a : actions) {
            if (a <= wallMs && a > last) {
                last = a;
            }
        }
        return last < 0 ? null : (wallMs - last) / 1000;
    }

    private static boolean due(long lastReportMono, long nowMono) {
        return lastReportMono < 0 || nowMono - lastReportMono >= SKIP_REPORT_EVERY_MS;
    }

    // In front is a weak signal: only a package that is known to be in front and is neither the player nor allowed counts
    private static boolean behindForeground(FirstAidConfig cfg, FirstAidObservation obs) {
        if (!Boolean.FALSE.equals(obs.playerInFront)) {
            return false;
        }
        return obs.topPackage == null || !cfg.allowedForeground.contains(obs.topPackage);
    }

    private void resetTimers() {
        c1Since = -1;
        c1Reflex = null;
        c2Since = -1;
    }

    private FirstAidDecision build(FirstAidDecision.Kind kind, FirstAidDecision.Reflex reflex,
                                   FirstAidDecision.Action action, FirstAidConfig cfg, FirstAidObservation obs,
                                   long conditionSec, int lastHour, Long sinceLast) {
        String id = "fa-" + Long.toString(obs.wallMs / 1000, 36) + "-" + (++counter);
        return new FirstAidDecision(kind, reflex, action, cfg.mode, id, conditionSec, lastHour,
                FirstAidConfig.CAP_PER_HOUR, sinceLast, obs.topPackage, obs.healthy, null);
    }
}
