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

import java.util.Map;

/**
 * One run of the fence, whatever started it: reads the settings, decides what may be touched, asks the machine and,
 * only when the machine asks for it, runs root. The Android side supplies the {@link Host} and calls {@link #run}
 * from its triggers (boot, the {@code :vpn} process start, a one-minute tick, a connectivity change, after an adbSession
 * opens adbd). Pure Java: every Android fact comes through the host.
 *
 * <p>Gating, in this order (the point is that a box whose configuration does not set {@code adb_firewall} behaves as
 * before):
 * <ol>
 *   <li>mode off and no rules recorded as loaded: nothing at all. No canary socket is opened (open ones are closed),
 *       no file is read, the box facts are not asked for, no root is run, no event is sent. The result is the state
 *       "off".</li>
 *   <li>a setting value this build does not know ({@link FenceSettings#badSetting}): nothing is checked, applied or
 *       removed; the state stays and the reason is {@code bad_setting}.</li>
 *   <li>not provisioned (the kiosk was never locked): the machine is told so ("not_provisioned"); still no canary
 *       socket and no root. The fence never starts before the flag is set. (Removing rules with mode off is
 *       step 1 or step 3, not this one, so a switch to off always works.)</li>
 *   <li>otherwise the canaries are connected (no root), and root is reached only when the machine answers APPLY or
 *       REMOVE: at the first run of a boot, when a canary shows a half gone, or to remove after a switch to off.
 *       A run on the one-minute tick with all three canaries refused therefore costs three local connects and no root.</li>
 * </ol>
 */
public final class FenceRunner {

    public enum Trigger {
        BOOT, VPN, TICK, NETWORK, SESSION, START
    }

    /** What the Android side supplies. */
    public interface Host {
        FenceSettings settings();

        FenceController.Env env();

        /** Changes at every boot (the boot count). */
        long bootId();

        long msSinceBoot();

        long nowMs();

        /** The tables /proc/net/tcp and /proc/net/tcp6 as text (null when unreadable). Read only for the adbd_root route. */
        String[] procNetTables();

        /** A runner over the launcher's local ADB client (shell uid). Asked for only when the route is su. */
        ShellRunner shellRunner();

        /** Told when the decision says the report must go out. */
        void report(FenceState state, Map<String, Object> payload);
    }

    private final Host host;
    private final FenceStore store;
    private final CanaryListeners listeners;
    private final FenceController controller;
    private Canaries lastCanaries;
    private FenceSettings lastSettings = FenceSettings.defaults();
    private FenceMachine.Persisted lastSaved;

    public FenceRunner(Host host, FenceStore store, CanaryListeners listeners) {
        this.host = host;
        this.store = store;
        this.listeners = listeners;
        FenceMachine machine = new FenceMachine(store.load());
        this.controller = new FenceController(machine, this::persist);
        this.lastSaved = machine.persisted();
    }

    public FenceMachine machine() {
        return controller.machine();
    }

    /** One run. Never throws. Returns the decision, or null when something unexpected went wrong. */
    public synchronized FenceMachine.Decision run(Trigger trigger) {
        try {
            return runLocked(trigger);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private FenceMachine.Decision runLocked(Trigger trigger) {
        FenceSettings s = host.settings();
        FenceMachine machine = controller.machine();
        boolean rulesLoaded = machine.persisted().rulesApplied;
        if (s.badSetting) {
            // a value this build does not know: nothing is checked, loaded or removed, the machine only says so
            FenceMachine.Inputs bad = new FenceMachine.Inputs(s, false, null, host.bootId(), host.msSinceBoot(), false);
            FenceMachine.Decision d = machine.tick(bad, host.nowMs());
            saveIfChanged();
            if (d.report) {
                host.report(d.state, FenceReport.toMap(machine, lastSettings, lastCanaries));
            }
            return d;
        }
        lastSettings = s;
        // mode off reads nothing and builds nothing: the state file is read, and the box facts asked for, only when on
        boolean provisioned = s.mode != FenceMode.OFF && store.provisioned();

        Canaries canaries = null;
        boolean foreign = false;
        boolean uncovered = false;
        boolean listening = false;
        String fingerprint = null;
        String paramsError = null;
        FenceController.Env env = null;
        boolean sockets = s.mode != FenceMode.OFF && provisioned;
        if (sockets) {
            canaries = listeners.check();
            env = host.env();
            try {
                fingerprint = FenceController.params(s, env).fingerprint();
            } catch (IllegalArgumentException e) {
                String m = e.getMessage();
                paramsError = m != null && m.startsWith("canary") ? "port_conflict" : "bad_params";
            }
            String[] tables = host.procNetTables();
            if (tables == null) {
                tables = new String[0];
            }
            if (s.route == RootRoute.ADBD_ROOT) {
                foreign = com.hmdm.launcher.impressbox.adb.ProcNetTcp.foreignSession(env.launcherUid, env.adbPorts,
                        tables);
            }
            java.util.List<Integer> covered = new java.util.ArrayList<>(env.adbPorts);
            covered.add(env.canaryIn);
            covered.add(env.canaryLocal);
            uncovered = !com.hmdm.launcher.impressbox.adb.ProcNetTcp.uncoveredAdbdPorts(covered, tables).isEmpty();
            for (int port : env.adbPorts) {
                listening |= com.hmdm.launcher.impressbox.adb.ProcNetTcp.listening(port, tables);
            }
        } else if (listeners.listening()) {
            listeners.close();
        }

        FenceMachine.Inputs in = new FenceMachine.Inputs(s, provisioned, canaries, host.bootId(), host.msSinceBoot(),
                foreign).fingerprint(fingerprint).uncoveredPort(uncovered).adbdListening(listening)
                .session(trigger == Trigger.SESSION).paramsError(paramsError);
        RootExecutor route = lazyRoute(s.route);
        FenceMachine.Decision d = controller.step(in, host.nowMs(), env, route);

        // right after an apply that worked the canaries are read again: the report carries what is true now
        FenceMachine.Decision post = null;
        Canaries shown = canaries;
        if (d.action == FenceMachine.Action.APPLY && d.state != FenceState.FAILED && sockets) {
            shown = listeners.check();
            post = machine.onPostApply(shown, host.nowMs());
        }
        lastCanaries = shown;
        saveIfChanged();
        boolean report = d.report || (post != null && post.report);
        FenceState reported = post != null ? post.state : d.state;
        if (report && (s.mode != FenceMode.OFF || rulesLoaded || machine.persisted().rulesApplied)) {
            host.report(reported, FenceReport.toMap(machine, s, shown));
        }
        return post != null ? new FenceMachine.Decision(d.action, post.state, post.reason, post.failure, report, 0) : d;
    }

    /** The executor of the route; the shell runner (the local ADB client) is only asked for when the route is su. */
    private RootExecutor lazyRoute(final RootRoute route) {
        return new RootExecutor() {
            @Override
            public String route() {
                return route.wire;
            }

            @Override
            public RootOutcome run(String script, long timeoutMs) {
                ShellRunner runner = route == RootRoute.SU ? host.shellRunner() : null;
                return RootRoutes.forRoute(route, runner).run(script, timeoutMs);
            }
        };
    }

    /** Called by the controller after a decision and before root runs. */
    private void persist(FenceMachine.Persisted p) {
        if (!p.equals(lastSaved)) {
            store.save(p);
            lastSaved = p;
        }
    }

    private void saveIfChanged() {
        persist(controller.machine().persisted());
    }

    /**
     * The "adb.fence" object of the status snapshot, or null while the fence is off and no rules were ever loaded
     * (the status stays as it was). Reads no socket and runs no root: it reports the last run.
     */
    public synchronized Map<String, Object> snapshot() {
        FenceMachine m = controller.machine();
        if (lastSettings.mode == FenceMode.OFF && !m.persisted().rulesApplied && m.state() == FenceState.OFF
                && m.reason() == null) {
            return null;
        }
        return FenceReport.toMap(m, lastSettings, lastCanaries);
    }
}
