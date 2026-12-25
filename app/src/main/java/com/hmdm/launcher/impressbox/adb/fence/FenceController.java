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

/**
 * Joins the pieces for one step: the machine decides, {@link FenceRules} writes the script, the {@link RootExecutor}
 * runs it, the machine hears the outcome. Root is reached from here and nowhere else, and only when the machine
 * returned APPLY or REMOVE, so with {@code adb_firewall=off} (the default) the executor is never called. Nothing
 * here is started by a timer yet; the Android side calls {@link #step} later.
 */
public final class FenceController {

    public static final long ROOT_TIMEOUT_MS = 30_000L;

    /** Values the rule builder needs that are facts of the box, not settings. */
    public static final class Env {
        public final java.util.List<Integer> adbPorts;
        public final int canaryIn;
        public final int canaryLocal;
        public final int launcherUid;

        public Env(java.util.List<Integer> adbPorts, int canaryIn, int canaryLocal, int launcherUid) {
            this.adbPorts = adbPorts;
            this.canaryIn = canaryIn;
            this.canaryLocal = canaryLocal;
            this.launcherUid = launcherUid;
        }
    }

    private final FenceMachine machine;
    private final java.util.function.Consumer<FenceMachine.Persisted> persist;

    public FenceController(FenceMachine machine) {
        this(machine, null);
    }

    /**
     * {@code persist} is told the machine's persisted part after the decision and BEFORE root runs, so "the rules may be
     * loaded" is on disk when a run starts (a launcher killed in the middle still knows it has to remove them).
     */
    public FenceController(FenceMachine machine, java.util.function.Consumer<FenceMachine.Persisted> persist) {
        this.machine = machine;
        this.persist = persist;
    }

    public FenceMachine machine() {
        return machine;
    }

    /** The rule parameters of these settings on this box; throws IllegalArgumentException when the builder refuses them. */
    public static FenceRules.Params params(FenceSettings s, Env env) {
        return new FenceRules.Params(s.mode, env.adbPorts, env.canaryIn, env.canaryLocal, env.launcherUid, s.vpnNet,
                s.denySrc);
    }

    /**
     * One decision and, if it asked for root, the root run. {@code route} is built from the same settings
     * ({@link RootRoutes#forRoute}); it is only used for APPLY and REMOVE.
     *
     * <p>In watch mode an apply that fails because a match or target is missing (the LOG target or the limit match are not
     * on every kernel) is tried once more without the log rules; only the result of that second run reaches the machine,
     * so the first failure does not count toward {@code fencePossible}.
     */
    public FenceMachine.Decision step(FenceMachine.Inputs in, long now, Env env, RootExecutor route) {
        FenceMachine.Decision d = machine.tick(in, now);
        if (d.action == FenceMachine.Action.APPLY || d.action == FenceMachine.Action.REMOVE) {
            if (persist != null) {
                persist.accept(machine.persisted());
            }
        }
        if (d.action == FenceMachine.Action.APPLY) {
            FenceRules.Params p = params(in.settings, env);
            RootOutcome out = route.run(FenceRules.applyScript(p), ROOT_TIMEOUT_MS);
            if (in.settings.mode == FenceMode.WATCH && out.kind == RootOutcome.Kind.HARD
                    && ("no_match".equals(out.reason) || "v6_failed".equals(out.reason))) {
                out = route.run(FenceRules.applyScript(p.withoutLog()), ROOT_TIMEOUT_MS);
            }
            FenceMachine.Decision after = machine.onRootResult(FenceMachine.Action.APPLY, out, now, localRefused(in, out));
            return merge(d, after);
        }
        if (d.action == FenceMachine.Action.REMOVE) {
            RootOutcome removeOut = route.run(FenceRules.removeScript(), ROOT_TIMEOUT_MS);
            FenceMachine.Decision after = machine.onRootResult(FenceMachine.Action.REMOVE,
                    removeOut, now, localRefused(in, removeOut));
            return merge(d, after);
        }
        return d;
    }

    /** Asked only after a soft adbd_away (no other outcome needs it). Without a check the /proc sign alone counts. */
    private static boolean localRefused(FenceMachine.Inputs in, RootOutcome out) {
        if (out.kind != RootOutcome.Kind.SOFT || !"adbd_away".equals(out.reason)) {
            return false;
        }
        return in.localRefused != null ? in.localRefused.getAsBoolean() : in.adbdListening;
    }

    private static FenceMachine.Decision merge(FenceMachine.Decision asked, FenceMachine.Decision after) {
        return new FenceMachine.Decision(asked.action, after.state, after.reason, after.failure,
                asked.report || after.report, 0);
    }
}
