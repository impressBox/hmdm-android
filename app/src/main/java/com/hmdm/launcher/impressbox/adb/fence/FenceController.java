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

    public FenceController(FenceMachine machine) {
        this.machine = machine;
    }

    public FenceMachine machine() {
        return machine;
    }

    /**
     * One decision and, if it asked for root, the root run. {@code route} is built from the same settings
     * ({@link RootRoutes#forRoute}); it is only used for APPLY and REMOVE.
     */
    public FenceMachine.Decision step(FenceMachine.Inputs in, long now, Env env, RootExecutor route) {
        FenceMachine.Decision d = machine.tick(in, now);
        if (d.action == FenceMachine.Action.APPLY) {
            String script = FenceRules.applyScript(new FenceRules.Params(in.settings.mode, env.adbPorts,
                    env.canaryIn, env.canaryLocal, env.launcherUid, in.settings.vpnNet, in.settings.denySrc));
            FenceMachine.Decision after = machine.onRootResult(FenceMachine.Action.APPLY,
                    route.run(script, ROOT_TIMEOUT_MS), now);
            return merge(d, after);
        }
        if (d.action == FenceMachine.Action.REMOVE) {
            FenceMachine.Decision after = machine.onRootResult(FenceMachine.Action.REMOVE,
                    route.run(FenceRules.removeScript(), ROOT_TIMEOUT_MS), now);
            return merge(d, after);
        }
        return d;
    }

    private static FenceMachine.Decision merge(FenceMachine.Decision asked, FenceMachine.Decision after) {
        return new FenceMachine.Decision(asked.action, after.state, after.reason, after.failure,
                asked.report || after.report, 0);
    }
}
