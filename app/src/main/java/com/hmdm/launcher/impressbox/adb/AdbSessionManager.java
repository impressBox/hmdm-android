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

package com.hmdm.launcher.impressbox.adb;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.launcher.impressbox.AdbPolicy;
import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.shell.AdbPortProof;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The on-demand ADB session (command {@code adbSession}, PLAN D3): opens ADB for a number of minutes, closes it at expiry,
 * at boot and on a close command, keeps the session on disk so a launcher restart does not lose it, and runs the dead-man
 * rule. No Android imports: the device, the clock and the event queue come in through {@link Device} and {@link Events},
 * so every path has a JVM test. {@code AdbKeeper} applies what this class decides to the device.
 *
 * <p>Locking (see {@link KeeperThread} for the whole order): the monitor of this object is a leaf, held only for short state
 * changes and the keeper thread's tick/restore/deadMan/hmdm* calls; it is never held while waiting for the keeper thread.
 * {@link #handle} (push thread only) takes {@code handleLock} instead, and waits for the keeper thread in
 * {@link Device#applySession} without holding the monitor. {@link #activeExpiryMs} reads a volatile snapshot: any thread.
 */
public final class AdbSessionManager {

    /** What the device looks like after the policy was applied. */
    public static final class Observation {
        public final boolean adbEnabled;
        /** adbd listens on the classic TCP port 5555 (the jump host can "adb connect"). */
        public final boolean tcpListening;
        /** proven (adbd answered the shell's peer proof), answers-unproven, or not listening. */
        public final AdbPortProof.State portState;
        public final boolean wirelessDebugging;
        /** How tcpListening was found: proc (/proc/net/tcp*) or connect (a local connect), for the log. */
        public final String portSource;

        public Observation(boolean adbEnabled, boolean tcpListening, boolean wirelessDebugging, String portSource) {
            this(adbEnabled, tcpListening ? AdbPortProof.State.PROVEN : AdbPortProof.State.CLOSED, wirelessDebugging, portSource);
        }

        public Observation(boolean adbEnabled, AdbPortProof.State portState, boolean wirelessDebugging, String portSource) {
            this.adbEnabled = adbEnabled;
            this.portState = portState;
            this.tcpListening = portState == AdbPortProof.State.PROVEN;
            this.wirelessDebugging = wirelessDebugging;
            this.portSource = portSource;
        }
    }

    public interface Device {
        /**
         * Gives the session end (epoch ms, 0 = no session) to the ADB keeper and applies the policy now. Blocking, bounded:
         * it waits for the keeper thread, so the caller must not hold the manager monitor. A caller on the keeper thread
         * itself gets nothing done here (its own check applies the policy next).
         */
        void applySession(long expiresAtMs);

        /** Reads ADB state; with {@code waitForPort} gives adbd a few seconds to start listening after it was opened. */
        Observation observe(boolean waitForPort);

        BootSnapshot boot();

        long nowMs();

        /** Uptime in ms (SystemClock.elapsedRealtime). */
        long elapsedMs();

        /**
         * Called by {@link AdbSessionManager#open} after adbd was seen listening (or the wait for it ran out), before the session is
         * reported open: the adbd port restriction (setting adb_firewall) runs now. Blocking, bounded, never on the
         * main thread. Returns true when it finished (also when there is nothing to do), false when it is still going:
         * the session is then reported with fence "pending" and the fence reports its own result later.
         */
        boolean afterAdbd();

        /** Runs the keeper's check once after {@code delayMs}, so the session ends on time. */
        void scheduleCheck(long delayMs);
    }

    public interface Events {
        void emit(String type, String severity, String message, Map<String, Object> payload);
    }

    public static final String EVENT_OPENED = "launcher.adb.session.opened";
    public static final String EVENT_CLOSED = "launcher.adb.session.closed";
    public static final String EVENT_STATE = "launcher.adb.state";

    private final AdbSessionStore store;
    private final HmdmContactStore contact;
    private final Device device;
    private final Events events;

    /** Serialises {@link #handle} (the push thread). Never taken by the keeper or the main thread. */
    private final Object handleLock = new Object();
    private AdbSessionRecord current;
    private volatile long expirySnapshot;
    private boolean restored;
    private boolean deadManOn;
    private int failedAttempts;

    public AdbSessionManager(AdbSessionStore store, HmdmContactStore contact, Device device, Events events) {
        this.store = store;
        this.contact = contact;
        this.device = device;
        this.events = events;
    }

    /** True once {@link #restore()} ran: the session on disk was judged against the boot. */
    public synchronized boolean isRestored() {
        return restored;
    }

    /** End of the open session (epoch ms), 0 when none. Reads a volatile copy: takes no lock, any thread. */
    public long activeExpiryMs() {
        return expirySnapshot;
    }

    private void setCurrent(AdbSessionRecord rec) {
        current = rec;
        expirySnapshot = rec == null ? 0 : rec.expiresAtMs;
    }

    // ---- start of the launcher process

    /**
     * Reads the session from disk. A device boot since it was opened closes it (event with reason boot); an end that has
     * passed closes it (expired); otherwise it stays open until its expiry, whoever restarted the launcher.
     * Call before the keeper's first check.
     */
    public synchronized void restore() {
        restored = true;
        AdbSessionRecord rec = store.load();
        if (rec == null) {
            setCurrent(null);
            return;
        }
        BootSnapshot now = device.boot();
        String boot = BootSnapshot.confirmedBy(rec.bootCount, rec.markerElapsedMs, rec.markerWallMs, now);
        long nowMs = device.nowMs();
        if (boot != null) {
            finish(rec, "boot", null, null, false);
        } else if (rec.expired(nowMs, device.elapsedMs(), true)) {
            finish(rec, "expired", null, null, true);
        } else {
            setCurrent(rec);
            device.scheduleCheck(Math.max(1000, remainingMs(rec)));
        }
    }

    // ---- periodic check and expiry

    /**
     * Ends the session that is over: its time has passed, or the configuration no longer allows it (adb_mode is not
     * on_demand, remote_shell is not on). Returns true when it ended one (the keeper then closes ADB).
     */
    public synchronized boolean tick(String adbModeSetting, String remoteShellSetting) {
        AdbSessionRecord rec = current;
        if (rec == null) {
            return false;
        }
        if (rec.expired(device.nowMs(), device.elapsedMs(), true)) {
            finish(rec, "expired", null, null, true);
            return true;
        }
        if (AdbPolicy.parseMode(adbModeSetting) != AdbPolicy.Mode.ON_DEMAND
                || !OnOffSetting.isOn(remoteShellSetting)) {
            finish(rec, "modeChanged", null, null, false);
            return true;
        }
        device.scheduleCheck(Math.max(1000, remainingMs(rec)));
        return false;
    }

    // ---- the command

    /**
     * Runs one adbSession command. Blocking (the keeper applies the policy and the device may need seconds to open the
     * port): push thread only, never the main thread. The answer is the real outcome, not "queued".
     */
    public CommandResult handle(String cmdId, String actor, int minutes, String remoteShellSetting, String adbModeSetting) {
        synchronized (handleLock) {
            AdbPolicy.Mode mode = AdbPolicy.parseMode(adbModeSetting);
            boolean hasSession;
            synchronized (this) {
                hasSession = current != null;
            }
            AdbSessionPlanner.Plan plan = AdbSessionPlanner.plan(OnOffSetting.isOn(remoteShellSetting), mode, minutes, hasSession);
            switch (plan.kind) {
                case OPEN:
                    return open(cmdId, actor, minutes, mode);
                case CLOSE:
                    return close(cmdId, actor, mode);
                case ALREADY_ON:
                case NOTHING_TO_CLOSE:
                    return new CommandResult(CommandCode.OK, plan.message, data(mode, device.observe(false), null, null));
                default:
                    return new CommandResult(plan.code, plan.message, data(mode, null, null, null));
            }
        }
    }

    private CommandResult open(String cmdId, String actor, int minutes, AdbPolicy.Mode mode) {
        long nowMs = device.nowMs();
        long elapsed = device.elapsedMs();
        long span = minutes * 60_000L;
        AdbSessionRecord before;
        AdbSessionRecord rec;
        synchronized (this) {
            before = current;
            if (before == null) {
                BootSnapshot b = device.boot();
                rec = new AdbSessionRecord(cmdId, actor, nowMs, nowMs + span, elapsed + span, cmdId, b.bootCount,
                        b.elapsedMs, b.wallMs);
            } else {
                rec = before.prolonged(cmdId, nowMs + span, elapsed + span);
            }
            if (!store.save(rec)) {
                // the session would be lost at the next restart: do not open it
                return new CommandResult(CommandCode.FAILED, "could not keep the ADB session on disk", null);
            }
            setCurrent(rec);
        }
        // outside the monitor: the keeper thread needs it to apply the policy
        device.applySession(rec.expiresAtMs);
        Observation obs = device.observe(true);
        if (!obs.adbEnabled) {
            // the policy could not turn ADB on (no WRITE_SECURE_SETTINGS?): do not promise a session
            synchronized (this) {
                setCurrent(before);
                if (before == null) {
                    store.clear();
                } else {
                    store.save(before);
                }
            }
            device.applySession(before == null ? 0 : before.expiresAtMs);
            return new CommandResult(CommandCode.FAILED, "ADB could not be turned on", data(mode, obs, null, null));
        }
        // adbd answers now (or the wait for it ran out): the fence runs here, not earlier
        boolean fenceDone = device.afterAdbd();
        device.scheduleCheck(span);
        boolean extended = before != null;
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("cmdId", cmdId);
        p.put("actor", actor);
        p.put("minutes", minutes);
        p.put("expiresAt", rec.expiresAtMs / 1000);
        p.put("tcpPort", obs.tcpListening ? ProcNetTcp.ADB_PORT : 0);
        p.put("portState", PortStates.wireName(obs.portState));
        p.put("wirelessDebugging", obs.wirelessDebugging);
        p.put("extended", extended);
        if (extended) {
            p.put("openedBy", rec.actor);
        }
        if (!fenceDone) {
            p.put("fence", "pending");
        }
        events.emit(EVENT_OPENED, "info", extended
                ? "ADB session of " + rec.actor + " prolonged by " + actor + ", " + minutes + " min"
                : "ADB session opened for " + actor + ", " + minutes + " min", p);
        ObjectNode d = data(mode, obs, rec.expiresAtMs / 1000, minutes);
        d.put("extended", extended);
        if (!fenceDone) {
            d.put("fence", "pending");
        }
        return new CommandResult(CommandCode.OK, "ADB open for " + minutes + " minutes, "
                + PortStates.describe(obs.portState, ProcNetTcp.ADB_PORT), d);
    }

    private CommandResult close(String cmdId, String actor, AdbPolicy.Mode mode) {
        AdbSessionRecord rec;
        synchronized (this) {
            rec = current;
        }
        if (rec != null) {
            finish(rec, "command", actor, cmdId, false);
        }
        return new CommandResult(CommandCode.OK, "ADB session closed", data(mode, device.observe(false), null, null));
    }

    /** Ends a session: forget it on disk and in memory, close ADB through the keeper, report. */
    private void finish(AdbSessionRecord rec, String reason, String closedBy, String closeCmdId, boolean knownEnd) {
        synchronized (this) {
            setCurrent(null);
            store.clear();
        }
        device.applySession(0);
        long nowMs = device.nowMs();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("cmdId", rec.cmdId);
        p.put("actor", rec.actor);
        p.put("reason", reason);
        if (closedBy != null) {
            p.put("closedBy", closedBy);
            p.put("closeCmdId", closeCmdId);
        }
        p.put("openedAt", rec.openedAtMs / 1000);
        String text;
        if (reason.equals("expired") && knownEnd) {
            long sec = Math.max(0, (rec.expiresAtMs - rec.openedAtMs) / 1000);
            p.put("durationSec", sec);
            text = "ADB session of " + rec.actor + " closed: expired after " + sec + " s";
        } else if (reason.equals("boot")) {
            text = "ADB session of " + rec.actor + " closed: the device booted";
        } else {
            long sec = Math.max(0, (nowMs - rec.openedAtMs) / 1000);
            p.put("durationSec", sec);
            text = "ADB session of " + rec.actor + " closed: " + reason + (closedBy != null ? " by " + closedBy : "")
                    + " after " + sec + " s";
        }
        events.emit(EVENT_CLOSED, "info", text, p);
    }

    // ---- dead-man rule

    /**
     * Whether ADB must be open for the dead-man rule now. Reports the change (reason deadman / deadmanEnd) once.
     * Cheap: reads one number; call at every keeper check.
     */
    public synchronized boolean deadMan(String adbModeSetting, String deadManSetting) {
        BootSnapshot boot = device.boot();
        long silentMs = contact.silenceMs(boot);
        boolean active = DeadManRule.active(OnOffSetting.isOn(deadManSetting), AdbPolicy.parseMode(adbModeSetting), silentMs,
                failedAttempts);
        if (active != deadManOn) {
            deadManOn = active;
            long silent = Math.max(0, silentMs / 1000);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("reason", active ? "deadman" : "deadmanEnd");
            p.put("adbMode", AdbPolicy.parseMode(adbModeSetting).value);
            p.put("silentSec", silent);
            events.emit(EVENT_STATE, active ? "warn" : "info", active
                    ? "HMDM silent for " + silent + " s: dead-man rule opens ADB"
                    : "HMDM answers again: dead-man rule ends, ADB follows adb_mode", p);
        }
        return active;
    }

    /**
     * HMDM answered: a successful configuration update or device info upload. Any thread. Returns true when the keeper
     * should look again now (the dead-man rule was holding ADB open, or this is the first answer after failures).
     */
    public synchronized boolean hmdmAnswered() {
        boolean recheck = deadManOn || failedAttempts > 0;
        failedAttempts = 0;
        contact.touch(device.boot());
        return recheck;
    }

    /** One attempt to reach HMDM failed (server or network error). Any thread. */
    public synchronized void hmdmFailed() {
        if (failedAttempts < Integer.MAX_VALUE) {
            failedAttempts++;
        }
    }

    // ---- helpers

    private long remainingMs(AdbSessionRecord rec) {
        long byWall = rec.expiresAtMs - device.nowMs();
        long byUptime = rec.expiresElapsedMs > 0 ? rec.expiresElapsedMs - device.elapsedMs() : Long.MAX_VALUE;
        return Math.min(byWall, byUptime);
    }

    private static ObjectNode data(AdbPolicy.Mode mode, Observation obs, Long expiresAtSec, Integer minutes) {
        ObjectNode d = CommandResult.newData();
        d.put("adbMode", mode.value);
        if (obs != null) {
            d.put("adbEnabled", obs.adbEnabled);
            d.put("tcpPort", obs.tcpListening ? ProcNetTcp.ADB_PORT : 0);
            d.put("tcpListening", obs.tcpListening);
            d.put("portState", PortStates.wireName(obs.portState));
            d.put("wirelessDebugging", obs.wirelessDebugging);
            d.put("portSource", obs.portSource);
        }
        if (expiresAtSec != null) {
            d.put("expiresAt", expiresAtSec);
        }
        if (minutes != null) {
            d.put("minutes", minutes);
        }
        if (mode == AdbPolicy.Mode.KEEP) {
            d.put("alwaysOn", true);
        }
        return d;
    }
}
