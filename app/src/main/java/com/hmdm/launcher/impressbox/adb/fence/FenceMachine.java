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
 *   <li>mode off: no root call, ever, unless this machine itself loaded rules before (then one REMOVE, at once);</li>
 *   <li>not provisioned yet: nothing is applied;</li>
 *   <li>the three canaries all refused: the fence is there, no root;</li>
 *   <li>otherwise (first look of a boot, or a canary shows a half gone): APPLY, once per try;</li>
 *   <li>soft failure: the next try is 5 minutes later; hard failure: no try until the next boot, and the boot is
 *       counted once ({@link #hardFailureBoots});</li>
 *   <li>route adbd_root only: while a connection that is not the launcher's is open, WAIT up to 30 minutes
 *       ({@code missing_deferred}).</li>
 * </ul>
 * After {@link #tick} returned APPLY or REMOVE the caller runs it and reports back with {@link #onRootResult}.
 */
public final class FenceMachine {

    public static final long RETRY_MS = 5 * 60 * 1000L;
    public static final long DEFER_MAX_MS = 30 * 60 * 1000L;
    /** After this many boots in a row with a hard failure the fence counts as impossible on this box. */
    public static final int HARD_BOOTS_LIMIT = 3;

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

        public Inputs(FenceSettings settings, boolean provisioned, Canaries canaries, long bootId, long msSinceBoot,
                      boolean foreignSession) {
            this.settings = settings;
            this.provisioned = provisioned;
            this.canaries = canaries;
            this.bootId = bootId;
            this.msSinceBoot = msSinceBoot;
            this.foreignSession = foreignSession;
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
        public final boolean rulesApplied;

        public Persisted(int hardFailureBoots, long hardCountedBoot, boolean rulesApplied) {
            this.hardFailureBoots = hardFailureBoots;
            this.hardCountedBoot = hardCountedBoot;
            this.rulesApplied = rulesApplied;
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

    private boolean rulesApplied;
    private int hardFailureBoots;
    private long hardCountedBoot = Long.MIN_VALUE;

    public FenceMachine() {
    }

    public FenceMachine(Persisted p) {
        this.rulesApplied = p.rulesApplied;
        this.hardFailureBoots = p.hardFailureBoots;
        this.hardCountedBoot = p.hardCountedBoot;
    }

    public Persisted persisted() {
        return new Persisted(hardFailureBoots, hardCountedBoot, rulesApplied);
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
        }
        FenceMode mode = in.settings.mode;
        lastMode = mode;
        RootRoute route = in.settings.route;

        if (mode == FenceMode.OFF) {
            if (!rulesApplied) {
                if (state != FenceState.OFF) {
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
            if (now < retryAt) {
                return decision(Action.WAIT, retryAt);
            }
            return decision(Action.REMOVE, 0);
        }

        if (!in.provisioned) {
            set(FenceState.OFF, "not_provisioned", null);
            return decision(Action.NONE, 0);
        }

        Canaries c = in.canaries;
        if (c != null && c.fenced()) {
            deferStart = -1;
            retryAt = 0;
            hardBlocked = false;
            rulesApplied = true;
            if (!appliedThisBoot) {
                appliedThisBoot = true;
                appliedAfterMs = in.msSinceBoot;
            }
            set(okState(mode), null, null);
            return decision(Action.NONE, 0);
        }

        boolean need = c == null || c.anyMissing() || !appliedThisBoot;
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
        if (now < retryAt) {
            return decision(Action.WAIT, retryAt);
        }
        if (lastApplyOk && lastApplyAt >= 0 && now - lastApplyAt < RETRY_MS) {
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
        return decision(Action.APPLY, 0);
    }

    /** The caller ran the APPLY or REMOVE that {@link #tick} asked for. */
    public Decision onRootResult(Action ran, RootOutcome outcome, long now) {
        if (ran != Action.APPLY && ran != Action.REMOVE) {
            throw new IllegalArgumentException("only APPLY and REMOVE are run");
        }
        if (outcome.kind == RootOutcome.Kind.OK) {
            retryAt = 0;
            if (ran == Action.APPLY) {
                boolean again = appliedThisBoot;
                rulesApplied = true;
                appliedThisBoot = true;
                lastApplyAt = now;
                lastApplyOk = true;
                hardFailureBoots = 0;
                if (again) {
                    reapplies++;
                } else {
                    appliedAfterMs = lastMsSinceBoot;
                }
                set(okState(lastMode), null, null);
            } else {
                rulesApplied = false;
                appliedThisBoot = false;
                lastApplyOk = false;
                set(FenceState.OFF, null, null);
            }
        } else if (outcome.kind == RootOutcome.Kind.SOFT) {
            lastApplyOk = false;
            retryAt = now + RETRY_MS;
            set(FenceState.FAILED, outcome.reason, "soft");
        } else {
            lastApplyOk = false;
            fail(outcome.reason, true);
        }
        return decision(Action.NONE, 0);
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
