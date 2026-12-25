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

package com.hmdm.launcher.impressbox.netguard;

import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandCode;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Network guard (PLAN D4): every network change runs as write record, apply, wait for HMDM, then keep or restore.
 * <ol>
 *   <li>capture what is needed to put the old state back;</li>
 *   <li>write the pending record to disk (phase {@code prepared}) - only then apply;</li>
 *   <li>apply, record the refined restore state, phase {@code verifying};</li>
 *   <li>probe HMDM every few seconds for {@code verifySeconds}: two successful probes a few seconds apart keep the
 *       change and clear the record (one answer can come from a connection that is still the old one); no such pair
 *       restores the old state and answers {@link CommandCode#ROLLED_BACK}.</li>
 * </ol>
 * A restore that fails is retried inside the running process with a growing pause ({@link #retryDelayMs}) and again at
 * every start, so a passing fault does not leave the box on the bad setting until the next restart.
 * A crash or a reboot in the middle leaves the record; {@link #recover()} at the next start restores (dead-man
 * restore), except for a restart inside the same boot and window while verifying: that resumes the wait.
 * One change at a time: a second {@link #run} while one is running or its record exists answers BUSY.
 * No Android classes here: the device side (capture, apply, restore, probe, clocks) is behind {@link Change} and
 * {@link Device}. {@code restore} must be idempotent (a crash inside apply can leave any state) and must find what
 * apply did by itself when the saved state does not say so.
 */
public final class NetworkGuard {

    public static final int DEFAULT_VERIFY_SECONDS = 90;
    public static final int MIN_VERIFY_SECONDS = 30;
    public static final int MAX_VERIFY_SECONDS = 300;
    /** After this many start-ups that could not restore, the record is dropped and an error event says so. */
    public static final int MAX_RESTORE_ATTEMPTS = 5;

    static final long SETTLE_MS = 3_000;
    static final long PROBE_INTERVAL_MS = 5_000;
    /** Pause between the two successful probes that keep a change. */
    static final long CONFIRM_GAP_MS = 5_000;
    static final int RESTORE_TRIES = 3;
    static final long RESTORE_PAUSE_MS = 2_000;

    public static final String EVENT_STARTED = "launcher.net.change.started";
    public static final String EVENT_APPLIED = "launcher.net.change.applied";
    public static final String EVENT_KEPT = "launcher.net.change.kept";
    public static final String EVENT_ROLLED_BACK = "launcher.net.change.rolledBack";
    public static final String EVENT_FAILED = "launcher.net.change.failed";
    public static final String EVENT_RESTORE_FAILED = "launcher.net.change.restoreFailed";
    public static final String EVENT_RECOVERING = "launcher.net.change.recovering";
    public static final String EVENT_ABANDONED = "launcher.net.change.abandoned";
    public static final String EVENT_RECORD_LOST = "launcher.net.change.recordLost";

    /** One change of one kind (wifiAdd, setProxy, ...). Holds the arguments, which the guard never sees. */
    public interface Change {
        String kind();

        /** The state to restore: opaque text, no secrets. Null or an exception means "cannot restore": nothing is applied. */
        String capture() throws Exception;

        /** Does the change. Returns a refined restore state (the added network id, say) or null to keep the captured one. */
        String apply() throws Exception;

        /**
         * As {@link #apply()}, but the change may hand over what it learned while it works ({@link Progress#refine}),
         * so the pending record holds it before the next system call (the id of a network just added, say). The
         * default ignores the progress.
         */
        default String apply(Progress progress) throws Exception {
            return apply();
        }
    }

    /** Lets a running apply put a more exact restore state on disk at once. Throws when the record cannot be written. */
    public interface Progress {
        void refine(String previous) throws Exception;
    }

    /** Runs a task later, on a thread of its own, for the in-process restore retries. */
    public interface Scheduler {
        void schedule(long delayMs, Runnable task);
    }

    /** A restore that cannot work until something outside changes (a missing permission): not counted as a start. */
    public static final class RestoreBlockedException extends Exception {
        public RestoreBlockedException(String message) {
            super(message);
        }
    }

    /** The device: restore by kind, the HMDM probe, the boot and the clocks. */
    public interface Device {
        /** Puts the old state back from the text {@link Change#capture} or {@link Change#apply} gave. Idempotent. */
        void restore(String kind, String previous) throws Exception;

        /** One lightweight authenticated request to the HMDM server (its own timeout); true when it answered. Never throws. */
        boolean hmdmReachable();

        /** Waits (bounded) until the system part that {@code kind} restores through is ready, e.g. Wi-Fi after a boot. */
        default void awaitReady(String kind) throws InterruptedException {
        }

        BootSnapshot boot();

        long nowMs();

        long elapsedMs();

        void sleep(long ms) throws InterruptedException;
    }

    public interface Events {
        void emit(String type, String severity, String message, Map<String, Object> payload);
    }

    public enum Verdict {
        /** HMDM answered after the change; kept. */
        KEPT(CommandCode.OK),
        /** HMDM did not answer in time; the old state is back. */
        ROLLED_BACK(CommandCode.ROLLED_BACK),
        /** The change itself failed (or the record could not be kept); the old state is back. */
        APPLY_FAILED(CommandCode.FAILED),
        /** The old state could not be put back; the record stays and every start tries again. */
        ROLLBACK_FAILED(CommandCode.FAILED),
        /** Another change is running or unfinished. Nothing was done. */
        BUSY(CommandCode.REFUSED),
        /** Nothing could be captured or recorded. Nothing was done. */
        NOT_STARTED(CommandCode.FAILED);

        public final CommandCode code;

        Verdict(CommandCode code) {
            this.code = code;
        }
    }

    public static final class Outcome {
        public final Verdict verdict;
        public final String cmdId;
        public final String kind;
        /** The restore state as captured (for the result of the command: previous mode, previous ssid ...). */
        public final String previous;
        public final int probes;
        public final long waitedMs;
        public final String detail;
        /** True when this is the outcome of a change that a former process started ({@link #recover}). */
        public final boolean recovered;

        Outcome(Verdict verdict, String cmdId, String kind, String previous, int probes, long waitedMs, String detail,
                boolean recovered) {
            this.verdict = verdict;
            this.cmdId = cmdId;
            this.kind = kind;
            this.previous = previous;
            this.probes = probes;
            this.waitedMs = waitedMs;
            this.detail = detail;
            this.recovered = recovered;
        }
    }

    private final GuardStore store;
    private final Device device;
    private final Events events;
    private final Scheduler scheduler;
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicBoolean retryScheduled = new AtomicBoolean();
    private int retryCount;

    /** A guard that never retries by itself (the retry then waits for the next start). */
    public NetworkGuard(GuardStore store, Device device, Events events) {
        this(store, device, events, null);
    }

    public NetworkGuard(GuardStore store, Device device, Events events, Scheduler scheduler) {
        this.store = store;
        this.device = device;
        this.events = events;
        this.scheduler = scheduler;
    }

    /** Pause before in-process restore retry number {@code n} (0-based): 1, 5, 15 minutes, then every hour. */
    public static long retryDelayMs(int n) {
        switch (n) {
            case 0:
                return 60_000L;
            case 1:
                return 5 * 60_000L;
            case 2:
                return 15 * 60_000L;
            default:
                return 60 * 60_000L;
        }
    }

    /** True while a change runs or its record is on disk. */
    public boolean busy() {
        return lock.isLocked() || store.exists();
    }

    /** Clamps to 30-300, default 90 for a missing value (0 or less). */
    public static int clampVerifySeconds(int requested) {
        if (requested <= 0) {
            return DEFAULT_VERIFY_SECONDS;
        }
        return Math.max(MIN_VERIFY_SECONDS, Math.min(MAX_VERIFY_SECONDS, requested));
    }

    /** Runs one guarded change. Blocks up to {@code verifySeconds} plus the apply and restore time. */
    public Outcome run(String cmdId, Change change, int verifySeconds) {
        if (!lock.tryLock()) {
            return busy(cmdId, change.kind(), "another network change is running");
        }
        try {
            if (store.exists()) {
                return busy(cmdId, change.kind(), "an earlier network change is not finished");
            }
            return runLocked(cmdId, change, clampVerifySeconds(verifySeconds));
        } finally {
            lock.unlock();
        }
    }

    private Outcome runLocked(String cmdId, Change change, int verifySeconds) {
        String kind = change.kind();
        String previous;
        try {
            previous = change.capture();
        } catch (Exception e) {
            previous = null;
            emit(EVENT_FAILED, "warn", "network change not started: cannot capture the state: " + e.getMessage(),
                    base(cmdId, kind, verifySeconds));
            return new Outcome(Verdict.NOT_STARTED, cmdId, kind, null, 0, 0, "cannot capture the current state", false);
        }
        if (previous == null) {
            emit(EVENT_FAILED, "warn", "network change not started: the current state cannot be restored",
                    base(cmdId, kind, verifySeconds));
            return new Outcome(Verdict.NOT_STARTED, cmdId, kind, null, 0, 0, "the current state cannot be restored", false);
        }
        BootSnapshot boot = device.boot();
        long wall = device.nowMs();
        long elapsed = device.elapsedMs();
        GuardRecord record = new GuardRecord(cmdId, kind, GuardRecord.PREPARED, previous, verifySeconds, wall,
                wall + verifySeconds * 1000L, elapsed + verifySeconds * 1000L, boot.bootCount, elapsed, wall, 0);
        // The record goes to disk first: if the process dies inside apply, the next start restores.
        if (!store.write(record)) {
            emit(EVENT_FAILED, "error", "network change not started: the pending record cannot be written",
                    base(cmdId, kind, verifySeconds));
            return new Outcome(Verdict.NOT_STARTED, cmdId, kind, previous, 0, 0, "cannot write the pending record", false);
        }
        emit(EVENT_STARTED, "info", "network change " + kind + " started", base(cmdId, kind, verifySeconds));
        final GuardRecord[] current = {record};
        String refined;
        try {
            refined = change.apply(newState -> {
                GuardRecord next = current[0].withPrevious(newState);
                if (!store.write(next)) {
                    throw new IllegalStateException("cannot write the pending record");
                }
                current[0] = next;
            });
        } catch (Exception e) {
            return restoreAfterFailure(current[0], "apply failed: " + e.getMessage());
        }
        record = current[0];
        if (refined != null) {
            record = record.withPrevious(refined);
        }
        record = record.withPhase(GuardRecord.VERIFYING);
        if (!store.write(record)) {
            return restoreAfterFailure(record, "cannot write the pending record");
        }
        emit(EVENT_APPLIED, "info", "network change " + kind + " applied, waiting for HMDM", base(cmdId, kind, verifySeconds));
        return verify(record, verifySeconds * 1000L, false);
    }

    /**
     * Start-up: finishes what a former process left. None when no record. A {@code verifying} record of the same boot
     * and still inside its window resumes the wait; anything else (reboot, window over, apply cut off, an earlier
     * failed restore) restores now. The caller sends the result of {@code outcome.cmdId} (ROLLED_BACK for a restore).
     */
    public Outcome recover() {
        if (!lock.tryLock()) {
            return null;
        }
        try {
            if (!store.exists()) {
                return null;
            }
            GuardRecord record = store.read();
            if (record == null) {
                store.clear();
                emit(EVENT_RECORD_LOST, "error", "pending network record is unreadable and was dropped",
                        new LinkedHashMap<String, Object>());
                return null;
            }
            boolean sameBoot = BootSnapshot.confirmedBy(record.bootCount, record.markerElapsedMs, record.markerWallMs,
                    device.boot()) == null;
            long window = windowLeftMs(record, sameBoot);
            Map<String, Object> p = base(record.cmdId, record.kind, record.verifySeconds);
            p.put("phase", record.phase);
            p.put("sameBoot", sameBoot);
            p.put("windowLeftMs", window);
            emit(EVENT_RECOVERING, "warn", "network change " + record.kind + " found at start (" + record.phase + ")", p);
            if (GuardRecord.RESTORING.equals(record.phase) && record.restoreAttempts >= MAX_RESTORE_ATTEMPTS) {
                store.clear();
                Map<String, Object> a = base(record.cmdId, record.kind, record.verifySeconds);
                a.put("attempts", record.restoreAttempts);
                emit(EVENT_ABANDONED, "error", "network restore given up after " + record.restoreAttempts
                        + " starts; the record is dropped", a);
                return new Outcome(Verdict.ROLLBACK_FAILED, record.cmdId, record.kind, record.previous, 0, 0,
                        "restore given up", true);
            }
            if (GuardRecord.VERIFYING.equals(record.phase) && sameBoot && window > 0) {
                return verify(record, window, true);
            }
            return rollback(record, 0, 0, sameBoot ? "restart while " + record.phase : "device restarted while "
                    + record.phase, true);
        } finally {
            lock.unlock();
        }
    }

    private long windowLeftMs(GuardRecord r, boolean sameBoot) {
        long left = r.deadlineWallMs - device.nowMs();
        if (sameBoot && r.deadlineElapsedMs > 0) {
            left = Math.min(left, r.deadlineElapsedMs - device.elapsedMs());
        }
        // a clock stepped back must not stretch the window
        return Math.max(0, Math.min(left, r.verifySeconds * 1000L));
    }

    private Outcome verify(GuardRecord record, long windowMs, boolean recovered) {
        long start = device.elapsedMs();
        long deadline = start + windowMs;
        int probes = 0;
        boolean confirming = false; // the last probe answered; the next one must too
        if (!pause(Math.min(SETTLE_MS, windowMs))) {
            return rollback(record, probes, device.elapsedMs() - start, "interrupted", recovered);
        }
        while (true) {
            probes++;
            boolean ok;
            try {
                ok = device.hmdmReachable();
            } catch (Exception e) {
                ok = false;
            }
            long waited = device.elapsedMs() - start;
            if (ok && confirming) {
                store.clear();
                Map<String, Object> p = base(record.cmdId, record.kind, record.verifySeconds);
                p.put("probes", probes);
                p.put("waitedMs", waited);
                p.put("recovered", recovered);
                emit(EVENT_KEPT, "info", "network change " + record.kind + " kept: HMDM answered twice", p);
                return new Outcome(Verdict.KEPT, record.cmdId, record.kind, record.previous, probes, waited, "HMDM answered",
                        recovered);
            }
            confirming = ok;
            if (ok) {
                // the second answer is wanted even when it falls just past the window: a change that passed once is
                // judged by two answers, not by the clock
                if (!pause(CONFIRM_GAP_MS)) {
                    return rollback(record, probes, device.elapsedMs() - start, "interrupted", recovered);
                }
                continue;
            }
            long remaining = deadline - device.elapsedMs();
            if (remaining <= 0) {
                return rollback(record, probes, waited, "HMDM not reachable within " + record.verifySeconds + " s", recovered);
            }
            if (!pause(Math.min(PROBE_INTERVAL_MS, remaining))) {
                return rollback(record, probes, device.elapsedMs() - start, "interrupted", recovered);
            }
        }
    }

    private Outcome restoreAfterFailure(GuardRecord record, String why) {
        Map<String, Object> p = base(record.cmdId, record.kind, record.verifySeconds);
        p.put("reason", why);
        emit(EVENT_FAILED, "warn", "network change " + record.kind + " failed: " + why, p);
        Outcome o = rollback(record, 0, 0, why, false);
        // the command failed rather than rolled back, unless the restore failed too
        return o.verdict == Verdict.ROLLED_BACK
                ? new Outcome(Verdict.APPLY_FAILED, o.cmdId, o.kind, o.previous, 0, 0, why, false) : o;
    }

    private Outcome rollback(GuardRecord record, int probes, long waited, String why, boolean recovered) {
        if (recovered) {
            try {
                device.awaitReady(record.kind); // after a boot the Wi-Fi list may not be there yet
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                // restore will say what is wrong
            }
        }
        RestoreError failure = tryRestore(record, RESTORE_TRIES);
        Map<String, Object> p = base(record.cmdId, record.kind, record.verifySeconds);
        p.put("reason", why);
        p.put("probes", probes);
        p.put("waitedMs", waited);
        p.put("recovered", recovered);
        if (failure == null) {
            store.clear();
            boolean reachable;
            try {
                reachable = device.hmdmReachable();
            } catch (Exception e) {
                reachable = false;
            }
            p.put("reachableAfterRestore", reachable);
            emit(EVENT_ROLLED_BACK, "warn", "network change " + record.kind + " rolled back: " + why, p);
            return new Outcome(Verdict.ROLLED_BACK, record.cmdId, record.kind, record.previous, probes, waited, why,
                    recovered);
        }
        // a restore that is blocked from outside (a missing permission) does not use up one of the starts
        int attempts = failure.blocked ? record.restoreAttempts : record.restoreAttempts + 1;
        store.write(record.withRestoreAttempts(attempts));
        p.put("error", failure.message);
        p.put("attempts", attempts);
        if (failure.blocked) {
            p.put("blocked", true);
        }
        emit(EVENT_RESTORE_FAILED, "error", "network change " + record.kind + " could not be restored: " + failure.message, p);
        scheduleRetry();
        return new Outcome(Verdict.ROLLBACK_FAILED, record.cmdId, record.kind, record.previous, probes, waited,
                "restore failed: " + failure.message, recovered);
    }

    private static final class RestoreError {
        final String message;
        final boolean blocked;

        RestoreError(String message, boolean blocked) {
            this.message = message;
            this.blocked = blocked;
        }
    }

    /** Null when the old state is back. A blocked restore stops at once: more tries would only repeat the refusal. */
    private RestoreError tryRestore(GuardRecord record, int tries) {
        RestoreError error = null;
        for (int i = 0; i < tries; i++) {
            try {
                device.restore(record.kind, record.previous);
                return null;
            } catch (RestoreBlockedException e) {
                return new RestoreError(String.valueOf(e.getMessage()), true);
            } catch (Exception e) {
                error = new RestoreError(String.valueOf(e.getMessage()), false);
                if (i + 1 < tries && !pause(RESTORE_PAUSE_MS)) {
                    break;
                }
            }
        }
        return error;
    }

    private void scheduleRetry() {
        if (scheduler == null || !retryScheduled.compareAndSet(false, true)) {
            return;
        }
        long delay = retryDelayMs(retryCount);
        try {
            scheduler.schedule(delay, this::retryRestore);
        } catch (RuntimeException e) {
            retryScheduled.set(false);
        }
    }

    /**
     * One in-process retry of a restore that failed (runs on the scheduler's thread). Does nothing when the record is
     * gone or is not a failed restore (a change still running, or a record for the next start to handle).
     */
    void retryRestore() {
        retryScheduled.set(false);
        if (!lock.tryLock()) {
            scheduleRetry();
            return;
        }
        try {
            if (!store.exists()) {
                retryCount = 0;
                return;
            }
            GuardRecord record = store.read();
            if (record == null || !GuardRecord.RESTORING.equals(record.phase)) {
                retryCount = 0;
                return;
            }
            retryCount++;
            RestoreError failure = tryRestore(record, 1);
            Map<String, Object> p = base(record.cmdId, record.kind, record.verifySeconds);
            p.put("retry", retryCount);
            if (failure == null) {
                store.clear();
                retryCount = 0;
                emit(EVENT_ROLLED_BACK, "warn", "network change " + record.kind + " restored by a later retry", p);
                return;
            }
            p.put("error", failure.message);
            p.put("attempts", record.restoreAttempts);
            emit(EVENT_RESTORE_FAILED, "error", "network change " + record.kind + " restore retry " + retryCount
                    + " failed: " + failure.message, p);
            scheduleRetry();
        } finally {
            lock.unlock();
        }
    }

    private Outcome busy(String cmdId, String kind, String why) {
        Map<String, Object> p = base(cmdId, kind, 0);
        p.put("reason", why);
        emit(EVENT_FAILED, "warn", "network change refused: " + why, p);
        return new Outcome(Verdict.BUSY, cmdId, kind, null, 0, 0, why, false);
    }

    private boolean pause(long ms) {
        if (ms <= 0) {
            return true;
        }
        try {
            device.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static Map<String, Object> base(String cmdId, String kind, int verifySeconds) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("cmdId", cmdId);
        p.put("kind", kind);
        if (verifySeconds > 0) {
            p.put("verifySeconds", verifySeconds);
        }
        return p;
    }

    private void emit(String type, String severity, String message, Map<String, Object> payload) {
        try {
            events.emit(type, severity, message, payload);
        } catch (RuntimeException e) {
            // events never break a restore
        }
    }
}
