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

import java.util.Objects;

/**
 * The state machine behind {@code adb.fence}. Pure Java: time and every observation come in as arguments, the
 * decisions go out, nothing here calls root.
 *
 * <p>Rules (all decisions are made in {@link #tick}):
 * <ul>
 *   <li>mode off: no root call, ever, unless this machine itself may have loaded rules (then one REMOVE, at once).
 *       "May have loaded" is written down BEFORE an apply runs ({@link Persisted#rulesApplied}), so a launcher killed
 *       in the middle still removes; rules do not survive a reboot, so a new boot clears the flag without root;</li>
 *   <li>an {@code adb_firewall} value this build does not know (not off, watch, on) changes nothing: the applied state
 *       stays, no rule is removed, the reason is {@code bad_setting};</li>
 *   <li>not provisioned yet: nothing is applied;</li>
 *   <li>the three canaries all refused and the applied parameters are the current ones: the fence is there, no root.
 *       When the parameters changed (mode, VPN net, deny list, ports, launcher uid; compared as a fingerprint stored
 *       with the applied rules) the rules are applied again although every canary still refuses;</li>
 *   <li>otherwise (first look of a boot, or a canary shows a half gone): APPLY, once per try;</li>
 *   <li>soft failure: the next try is 5 minutes later (a session open ignores that wait when the reason was
 *       {@code adbd_away}); hard failure: no try until the next boot, and the boot is counted once
 *       ({@link #hardFailureBoots}). A change of mode or route clears the block and the count;</li>
 *   <li>{@link #APPLY_STREAK_LIMIT} applies in a row that leave a canary accepted make it a hard failure;</li>
 *   <li>route adbd_root only: while a connection that is not the launcher's is open, WAIT up to 30 minutes
 *       ({@code missing_deferred}).</li>
 * </ul>
 * After {@link #tick} returned APPLY or REMOVE the caller runs it and reports back with {@link #onRootResult}; after an
 * APPLY that worked it reads the canaries again and reports them with {@link #onPostApply}.
 */
public final class FenceMachine {

    public static final long RETRY_MS = 5 * 60 * 1000L;
    public static final long DEFER_MAX_MS = 30 * 60 * 1000L;
    /** After this many boots in a row with a hard failure the fence counts as impossible on this box. */
    public static final int HARD_BOOTS_LIMIT = 3;
    /** This many applies in a row that leave a canary accepted end in a hard failure for the boot. */
    public static final int APPLY_STREAK_LIMIT = 3;
    /** This many failed removes in a row end in a hard {@code remove_failed} for the boot (the rules go at a reboot anyway). */
    public static final int REMOVE_STREAK_LIMIT = 3;
    /** After a session run found no adbd the next try is the next one-minute tick, not 5 minutes. */
    public static final long SESSION_RETRY_MS = 60 * 1000L;

    public enum Action { NONE, APPLY, REMOVE, WAIT }

    /** What the caller observed. {@code canaries} is null before the first check. */
    public static final class Inputs {
        public final FenceSettings settings;
        public final boolean provisioned;
        public final Canaries canaries;
        /** Changes at every boot (for example the boot count); a new value means a new boot. */
        public final long bootId;
        public final long msSinceBoot;
        /** A connection to the adbd port that the launcher did not make is open (read without root). */
        public final boolean foreignSession;
        /** {@link FenceRules.Params#fingerprint} of the parameters that would be applied now; null = not compared. */
        public String fingerprint;
        /** adbd listens (all interfaces, uid shell or root) on a port the jumps do not cover. */
        public boolean uncoveredPort;
        /** adbd is seen listening on one of its ports in /proc/net/tcp (false when the table cannot be read). */
        public boolean adbdListening;
        /** The run was started by a session that opens adbd. */
        public boolean session;
        /** The rule builder refused the parameters (for example a port clash): the reason code, else null. */
        public String paramsError;
        /**
         * Asked only after a soft {@code adbd_away}: is the launcher's own local client really refused? True only when a
         * FRESH connect to 127.0.0.1:port was refused while /proc/net/tcp shows the port listening. Null = use
         * {@link #adbdListening} (older callers).
         */
        public java.util.function.BooleanSupplier localRefused;

        public Inputs(FenceSettings settings, boolean provisioned, Canaries canaries, long bootId, long msSinceBoot,
                      boolean foreignSession) {
            this.settings = settings;
            this.provisioned = provisioned;
            this.canaries = canaries;
            this.bootId = bootId;
            this.msSinceBoot = msSinceBoot;
            this.foreignSession = foreignSession;
        }

        public Inputs fingerprint(String f) {
            this.fingerprint = f;
            return this;
        }

        public Inputs uncoveredPort(boolean v) {
            this.uncoveredPort = v;
            return this;
        }

        public Inputs adbdListening(boolean v) {
            this.adbdListening = v;
            return this;
        }

        public Inputs session(boolean v) {
            this.session = v;
            return this;
        }

        public Inputs localRefused(java.util.function.BooleanSupplier v) {
            this.localRefused = v;
            return this;
        }

        public Inputs paramsError(String v) {
            this.paramsError = v;
            return this;
        }
    }

    public static final class Decision {
        public final Action action;
        public final FenceState state;
        public final String reason;
        /** "hard" or "soft" while the state is failed, else null. */
        public final String failure;
        /** The state, reason or failure changed since the last report: send the event. */
        public final boolean report;
        /** For WAIT: the time (ms, caller's clock) at which the next try is allowed; 0 when it is not a time. */
        public final long waitUntilMs;

        Decision(Action action, FenceState state, String reason, String failure, boolean report, long waitUntilMs) {
            this.action = action;
            this.state = state;
            this.reason = reason;
            this.failure = failure;
            this.report = report;
            this.waitUntilMs = waitUntilMs;
        }
    }

    /** The part of the state that must survive a launcher restart. */
    public static final class Persisted {
        public final int hardFailureBoots;
        public final long hardCountedBoot;
        /** The rules MAY be loaded (written before an apply runs, cleared only by a good remove or a new boot). */
        public final boolean rulesApplied;
        /** Fingerprint of the parameters of the last apply that worked; null when unknown (after a failed apply). */
        public final String fingerprint;
        /** The boot of the last apply attempt, or {@link Long#MIN_VALUE} when unknown. */
        public final long appliedBoot;
        /** The mode and route of the last tick ("on|su"), or null; a change clears the hard-failure block. */
        public final String config;

        public Persisted(int hardFailureBoots, long hardCountedBoot, boolean rulesApplied) {
            this(hardFailureBoots, hardCountedBoot, rulesApplied, null, Long.MIN_VALUE, null);
        }

        public Persisted(int hardFailureBoots, long hardCountedBoot, boolean rulesApplied, String fingerprint,
                         long appliedBoot, String config) {
            this.hardFailureBoots = hardFailureBoots;
            this.hardCountedBoot = hardCountedBoot;
            this.rulesApplied = rulesApplied;
            this.fingerprint = fingerprint;
            this.appliedBoot = appliedBoot;
            this.config = config;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Persisted)) {
                return false;
            }
            Persisted p = (Persisted) o;
            return p.hardFailureBoots == hardFailureBoots && p.hardCountedBoot == hardCountedBoot
                    && p.rulesApplied == rulesApplied && Objects.equals(p.fingerprint, fingerprint)
                    && p.appliedBoot == appliedBoot && Objects.equals(p.config, config);
        }

        @Override
        public int hashCode() {
            return Objects.hash(hardFailureBoots, hardCountedBoot, rulesApplied, fingerprint, appliedBoot, config);
        }
    }

    private FenceState state = FenceState.OFF;
    private String reason;
    private String failure;
    private String lastReported = key(FenceState.OFF, null, null);

    private long bootId = Long.MIN_VALUE;
    private boolean appliedThisBoot;
    private int reapplies;
    private long appliedAfterMs = -1;
    private long retryAt;
    private boolean hardBlocked;
    private long deferStart = -1;
    private long lastApplyAt = -1;
    private boolean lastApplyOk;
    private long lastMsSinceBoot;
    /** The mode of the last tick: an apply that succeeds is reported as watching or applied by it. */
    private FenceMode lastMode = FenceMode.OFF;
    private int applyStreak;
    private boolean lastSoftAdbdAway;
    private boolean attemptLoadedBefore;
    private String pendingFingerprint;
    private boolean fencedNow;
    private boolean lastSession;
    private int removeStreak;
    /** The kernel has no IPv6 filter table (seen this boot): the IPv4 canaries alone decide "fenced". */
    private boolean v6Unavailable;

    private boolean rulesApplied;
    private int hardFailureBoots;
    private long hardCountedBoot = Long.MIN_VALUE;
    private String appliedFingerprint;
    private long appliedBoot = Long.MIN_VALUE;
    private String config;

    public FenceMachine() {
    }

    public FenceMachine(Persisted p) {
        this.rulesApplied = p.rulesApplied;
        this.hardFailureBoots = p.hardFailureBoots;
        this.hardCountedBoot = p.hardCountedBoot;
        this.appliedFingerprint = p.fingerprint;
        this.appliedBoot = p.appliedBoot;
        this.config = p.config;
    }

    public Persisted persisted() {
        return new Persisted(hardFailureBoots, hardCountedBoot, rulesApplied, appliedFingerprint, appliedBoot, config);
    }

    public FenceState state() {
        return state;
    }

    public String reason() {
        return reason;
    }

    public String failure() {
        return failure;
    }

    public int reapplies() {
        return reapplies;
    }

    /** Milliseconds after boot at which this boot's apply (or first sight of the rules) happened; -1 when none yet. */
    public long appliedAfterMs() {
        return appliedAfterMs;
    }

    public int hardFailureBoots() {
        return hardFailureBoots;
    }

    /**
     * All three canaries refused, the applied parameters are the current ones and adbd listens on no port the jumps
     * leave out. False for any other state (also for {@code uncovered_port}).
     */
    public boolean fenced() {
        return fencedNow;
    }

    /** False after {@link #HARD_BOOTS_LIMIT} boots in a row with a hard failure (the input of adb_mode auto rows 6-7). */
    public boolean fencePossible() {
        return hardFailureBoots < HARD_BOOTS_LIMIT;
    }

    public Decision tick(Inputs in, long now) {
        lastMsSinceBoot = in.msSinceBoot;
        if (in.bootId != bootId) {
            bootId = in.bootId;
            appliedThisBoot = false;
            reapplies = 0;
            appliedAfterMs = -1;
            retryAt = 0;
            hardBlocked = false;
            deferStart = -1;
            lastApplyAt = -1;
            lastApplyOk = false;
            applyStreak = 0;
            removeStreak = 0;
            v6Unavailable = false;
            lastSoftAdbdAway = false;
        }
        lastSession = in.session;
        // the rules do not survive a reboot: a flag from an earlier boot is stale and needs no root to clear
        if (rulesApplied && appliedBoot != Long.MIN_VALUE && appliedBoot != in.bootId) {
            rulesApplied = false;
            appliedFingerprint = null;
            appliedBoot = Long.MIN_VALUE;
        }
        if (in.settings.badSetting) {
            // an unknown value is not "off": keep the applied state, remove nothing
            fencedNow = false;
            set(state, "bad_setting", failure);
            return decision(Action.NONE, 0);
        }
        FenceMode mode = in.settings.mode;
        lastMode = mode;
        RootRoute route = in.settings.route;

        String cfg = mode.name() + "|" + route.wire;
        if (config != null && !config.equals(cfg)) {
            // another mode or route is a new situation: an earlier hard failure no longer applies
            hardBlocked = false;
            retryAt = 0;
            deferStart = -1;
            applyStreak = 0;
            removeStreak = 0;
            lastSoftAdbdAway = false;
            hardFailureBoots = 0;
            hardCountedBoot = Long.MIN_VALUE;
        }
        config = cfg;

        if (mode == FenceMode.OFF) {
            fencedNow = false;
            if (!rulesApplied) {
                if (state != FenceState.OFF || reason != null || failure != null) {
                    set(FenceState.OFF, null, null);
                }
                return decision(Action.NONE, 0);
            }
            if (route == RootRoute.NONE) {
                fail("no_root_route", true);
                return decision(Action.NONE, 0);
            }
            if (hardBlocked) {
                return decision(Action.WAIT, 0);
            }
            if (now < retryAt && !(in.session && lastSoftAdbdAway)) {
                return decision(Action.WAIT, retryAt);
            }
            attemptLoadedBefore = true;
            return decision(Action.REMOVE, 0);
        }

        if (!in.provisioned) {
            fencedNow = false;
            set(FenceState.OFF, "not_provisioned", null);
            return decision(Action.NONE, 0);
        }
        if (in.paramsError != null) {
            fencedNow = false;
            fail(in.paramsError, true);
            return decision(Action.NONE, 0);
        }

        Canaries c = in.canaries;
        boolean paramsChanged = in.fingerprint != null && !in.fingerprint.equals(appliedFingerprint);
        boolean isFenced = c != null && (v6Unavailable ? c.fencedV4() : c.fenced());
        boolean isMissing = c != null && (v6Unavailable ? c.anyMissingV4() : c.anyMissing());
        if (isFenced && !paramsChanged) {
            deferStart = -1;
            retryAt = 0;
            hardBlocked = false;
            rulesApplied = true;
            appliedBoot = in.bootId;
            if (!appliedThisBoot) {
                appliedThisBoot = true;
                appliedAfterMs = in.msSinceBoot;
            }
            if (in.uncoveredPort) {
                // adbd listens where no jump reaches: not fenced, and root cannot help until the ports are known
                fencedNow = false;
                set(FenceState.FAILED, "uncovered_port", "soft");
                return decision(Action.NONE, 0);
            }
            fencedNow = true;
            set(okState(mode), v6Reason(), null);
            return decision(Action.NONE, 0);
        }
        fencedNow = false;

        boolean need = c == null || isMissing || !appliedThisBoot || paramsChanged;
        if (!need) {
            return decision(Action.NONE, 0);
        }
        if (hardBlocked) {
            return decision(Action.WAIT, 0);
        }
        if (route == RootRoute.NONE) {
            fail("no_root_route", true);
            return decision(Action.NONE, 0);
        }
        if (now < retryAt && !(in.session && lastSoftAdbdAway)) {
            return decision(Action.WAIT, retryAt);
        }
        if (!paramsChanged && lastApplyOk && lastApplyAt >= 0 && now - lastApplyAt < RETRY_MS) {
            // the last apply reported success but a canary still shows a half gone: do not hammer root
            retryAt = lastApplyAt + RETRY_MS;
            lastApplyOk = false;
            set(FenceState.FAILED, "canary_missing_after_apply", "soft");
            return decision(Action.WAIT, retryAt);
        }
        if (route == RootRoute.ADBD_ROOT && in.foreignSession) {
            if (deferStart < 0) {
                deferStart = now;
            }
            if (now - deferStart < DEFER_MAX_MS) {
                set(FenceState.MISSING_DEFERRED, "foreign_session", null);
                return decision(Action.WAIT, deferStart + DEFER_MAX_MS);
            }
        }
        deferStart = -1;
        // "may be loaded" is written down before the run (the caller persists after this decision)
        attemptLoadedBefore = rulesApplied && appliedBoot == in.bootId;
        rulesApplied = true;
        appliedBoot = in.bootId;
        pendingFingerprint = in.fingerprint;
        appliedFingerprint = null;
        return decision(Action.APPLY, 0);
    }

    /** The caller ran the APPLY or REMOVE that {@link #tick} asked for. */
    public Decision onRootResult(Action ran, RootOutcome outcome, long now) {
        return onRootResult(ran, outcome, now, false);
    }

    /**
     * Same, with what the caller saw of adbd: {@code localRefused} true means the launcher's own FRESH connect to the
     * adbd port was refused while /proc shows the port listening (the caller checks both; with /proc unreadable it passes
     * false). Then a soft {@code adbd_away} on a box whose rules were loaded is {@code local_locked_out} (hard: a reboot
     * clears the rules); otherwise it stays a soft {@code adbd_away}.
     */
    public Decision onRootResult(Action ran, RootOutcome outcome, long now, boolean localRefused) {
        if (ran != Action.APPLY && ran != Action.REMOVE) {
            throw new IllegalArgumentException("only APPLY and REMOVE are run");
        }
        lastSoftAdbdAway = false;
        if (outcome.kind == RootOutcome.Kind.OK) {
            retryAt = 0;
            if (ran == Action.APPLY) {
                boolean again = appliedThisBoot;
                rulesApplied = true;
                appliedFingerprint = pendingFingerprint;
                appliedThisBoot = true;
                lastApplyAt = now;
                lastApplyOk = true;
                hardFailureBoots = 0;
                v6Unavailable = outcome.isV6Unavailable();
                if (again) {
                    reapplies++;
                } else {
                    appliedAfterMs = lastMsSinceBoot;
                }
                set(okState(lastMode), v6Reason(), null);
            } else {
                removeStreak = 0;
                rulesApplied = false;
                appliedFingerprint = null;
                appliedBoot = Long.MIN_VALUE;
                appliedThisBoot = false;
                lastApplyOk = false;
                fencedNow = false;
                set(FenceState.OFF, null, null);
            }
        } else if (outcome.kind == RootOutcome.Kind.SOFT) {
            lastApplyOk = false;
            boolean away = "adbd_away".equals(outcome.reason);
            if (away && localRefused && attemptLoadedBefore) {
                fail("local_locked_out", true);
            } else if (ran == Action.REMOVE && !away && ++removeStreak >= REMOVE_STREAK_LIMIT) {
                // the same three strikes as for apply: the rules go at the next reboot anyway
                fail("remove_failed", true);
            } else {
                // a session run that found no adbd tries again at the next tick: the session may open adbd any minute
                retryAt = now + (away && lastSession ? SESSION_RETRY_MS : RETRY_MS);
                lastSoftAdbdAway = away;
                set(FenceState.FAILED, outcome.reason, "soft");
            }
        } else {
            lastApplyOk = false;
            fail(outcome.reason, true);
        }
        return decision(Action.NONE, 0);
    }

    /**
     * The canaries read again right after an apply that worked. All refused: the streak of bad applies ends. A canary
     * still accepted: soft failure (next try in 5 minutes), and after {@link #APPLY_STREAK_LIMIT} such applies in a row a
     * hard failure for this boot. Unknown results change nothing. The report that follows carries these canaries.
     */
    public Decision onPostApply(Canaries after, long now) {
        if (after != null) {
            if (v6Unavailable ? after.fencedV4() : after.fenced()) {
                applyStreak = 0;
            } else if (v6Unavailable ? after.anyMissingV4() : after.anyMissing()) {
                applyStreak++;
                fencedNow = false;
                if (applyStreak >= APPLY_STREAK_LIMIT) {
                    fail("canary_missing_after_apply", true);
                } else {
                    retryAt = now + RETRY_MS;
                    set(FenceState.FAILED, "canary_missing_after_apply", "soft");
                }
            }
        }
        return decision(Action.NONE, 0);
    }

    /** Informational reason of a fence that holds for IPv4 only because the kernel has no IPv6 filter table. */
    private String v6Reason() {
        return v6Unavailable ? RootOutcome.V6_UNAVAILABLE : null;
    }

    private FenceState okState(FenceMode mode) {
        if (mode == FenceMode.WATCH) {
            return FenceState.WATCHING;
        }
        return reapplies > 0 ? FenceState.REAPPLIED : FenceState.APPLIED;
    }

    private void fail(String why, boolean hard) {
        if (hard) {
            hardBlocked = true;
            if (hardCountedBoot != bootId) {
                hardCountedBoot = bootId;
                hardFailureBoots++;
            }
        }
        set(FenceState.FAILED, why, hard ? "hard" : "soft");
    }

    private void set(FenceState s, String r, String f) {
        state = s;
        reason = r;
        failure = f;
    }

    private Decision decision(Action a, long waitUntil) {
        String k = key(state, reason, failure);
        boolean changed = !Objects.equals(k, lastReported);
        lastReported = k;
        return new Decision(a, state, reason, failure, changed, waitUntil);
    }

    private static String key(FenceState s, String r, String f) {
        return s.wire + "|" + r + "|" + f;
    }
}
