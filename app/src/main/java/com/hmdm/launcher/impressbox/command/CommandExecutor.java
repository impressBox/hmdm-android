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

package com.hmdm.launcher.impressbox.command;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The one executor behind both callers (signed push, local API). Order, as in the contract: known command and caller,
 * a handler exists, Android version, privilege, limit, then the action. A command that is refused before or by its
 * handler does not use a limit. Events: {@code started} when the action begins, {@code result} when it is final; a
 * command that waits for its effect leaves a record on disk and sends the result later (see {@link PendingStore}).
 * The {@code received} stage belongs to the entry (the push entry knows the key id and the verifier's refusals).
 */
public final class CommandExecutor {

    private final DeviceEnv env;
    private final ServerTimeSource time;
    private final LimitTracker limits;
    private final PendingStore pending;
    private final EventSink sink;

    public CommandExecutor(DeviceEnv env, ServerTimeSource time, LimitTracker limits, PendingStore pending,
                           EventSink sink) {
        this.env = env;
        this.time = time;
        this.limits = limits;
        this.pending = pending;
        this.sink = sink;
    }

    /**
     * Runs the command and returns its result. For a command that waits for its effect the result is OK with the
     * message "started, result follows"; the final result goes out as an event when the effect is seen.
     */
    public CommandResult execute(CommandRequest r, HandlerRegistry handlers) {
        final long began = System.nanoTime();
        CommandPolicy.Entry spec = CommandPolicy.get(r.cmd);
        if (r.caller == CallerType.LOCAL_API) {
            // the push entry reports "received" itself (it knows the key and the refusals of the verifier)
            emit(spec, EventSink.INFO, CommandEvents.received(r, null));
        }
        if (spec == null || !callerAllowed(r.caller, spec)) {
            return finish(r, spec, began, CommandResult.of(CommandCode.UNKNOWN_COMMAND, "unknown command " + r.cmd));
        }
        // a person at work on the player or the shell: first aid keeps out of the way for a while (not its own commands)
        com.hmdm.launcher.impressbox.OperatorActivity.shared().note(r.cmd, r.caller);
        CommandHandler handler = handlers.find(r.cmd);
        if (handler == null) {
            return finish(r, spec, began, CommandResult.of(CommandCode.UNSUPPORTED, r.cmd + " is not implemented in this launcher"));
        }
        if (env.sdk() < spec.minSdk) {
            return finish(r, spec, began, CommandResult.of(CommandCode.UNSUPPORTED,
                    r.cmd + " needs Android API " + spec.minSdk + ", this device has " + env.sdk()));
        }
        CommandResult gated = env.gate(r.cmd); // impressBox P3.7: configuration switches (remote_shell) come before privilege
        if (gated != null) {
            return finish(r, spec, began, gated);
        }
        if (!env.has(spec.level)) {
            if (spec.level == CommandPolicy.Level.L0) {
                return finish(r, spec, began, CommandResult.of(CommandCode.NOT_DEVICE_OWNER, "the launcher is not the device owner"));
            }
            ObjectNode d = CommandResult.newData();
            d.put("needs", spec.level.name());
            d.put("has", env.reached());
            return finish(r, spec, began, new CommandResult(CommandCode.NEEDS_PRIVILEGE,
                    r.cmd + " needs " + spec.level + ", this device has " + env.reached(), d));
        }
        long now = time.nowSeconds();
        boolean exempt = CommandPolicy.limitExempt(r.cmd, r.args, r.caller);
        long wait = exempt ? 0 : limits.tryAcquire(r.cmd, now);
        if (wait > 0) {
            ObjectNode d = CommandResult.newData();
            d.put("retryAfterSeconds", wait);
            return finish(r, spec, began, new CommandResult(CommandCode.RATE_LIMITED,
                    r.cmd + " limit used up, retry in " + wait + " s", d));
        }

        emit(spec, EventSink.INFO, CommandEvents.started(r));
        CommandOutcome outcome;
        try {
            outcome = handler.run(r);
        } catch (SecurityException e) {
            outcome = CommandOutcome.done(CommandResult.of(CommandCode.REFUSED, "the system refused: " + e.getMessage()));
        } catch (Throwable e) {
            // also an Error (out of memory, a missing class on an old Android): one command must not end the worker
            outcome = CommandOutcome.done(CommandResult.of(CommandCode.FAILED,
                    e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
        if (outcome == null) {
            outcome = CommandOutcome.done(CommandResult.of(CommandCode.FAILED, "the command gave no result"));
        }
        if (outcome.isPending()) {
            PendingStore.Record rec = new PendingStore.Record(r.id, r.cmd, r.actor, outcome.awaiting, outcome.anchor,
                    now, outcome.deadlineSeconds, outcome.marker == null ? -1 : outcome.marker.elapsedMs,
                    outcome.marker == null ? 0 : outcome.marker.wallMs, r.caller.label);
            if (!pending.put(rec)) {
                // the result could not be promised after a reboot; say so now
                return finish(r, spec, began, CommandResult.of(CommandCode.FAILED, "could not keep the pending result on disk"));
            }
            if (outcome.afterRecord != null) {
                try {
                    outcome.afterRecord.run();
                } catch (Throwable e) {
                    pending.remove(r.id);
                    return finish(r, spec, began, CommandResult.of(CommandCode.FAILED,
                            "could not start the action: " + e.getClass().getSimpleName() + ": " + e.getMessage()));
                }
            }
            scheduleDeadline(rec);
            return CommandResult.ok("started, the result follows when the effect is seen");
        }
        CommandResult res = outcome.result;
        if (res.isRefusal() && !exempt) {
            limits.refund(r.cmd, now);
        }
        return finish(r, spec, began, res);
    }

    // impressBox P6.1: first aid is a third caller; it may run only the two player commands, with the limits of the push path
    private static boolean callerAllowed(CallerType caller, CommandPolicy.Entry spec) {
        switch (caller) {
            case PUSH:
                return spec.push;
            case FIRST_AID:
                return spec.push && CommandPolicy.firstAidAllowed(spec.name);
            default:
                return spec.localApi;
        }
    }

    /** Runs a task after a delay on a thread of its own (the real one is a daemon timer; a test passes its own). */
    public interface DeadlineTimer {
        void schedule(long delaySeconds, Runnable task);
    }

    private DeadlineTimer timer;
    private java.util.function.Supplier<BootSnapshot> bootSource;

    /**
     * A pending reboot record that nobody finishes is resolved FAILED at its deadline while the process runs (not only
     * at the next launcher start). {@code boot} gives the boot state at that moment.
     */
    public void setDeadlineTimer(DeadlineTimer timer, java.util.function.Supplier<BootSnapshot> boot) {
        this.timer = timer;
        this.bootSource = boot;
    }

    private void scheduleDeadline(PendingStore.Record rec) {
        DeadlineTimer t = timer;
        // reboot only: other waits (the network guard) have a finisher of their own that must not be overtaken
        if (t == null || bootSource == null || !PendingStore.AWAIT_REBOOT.equals(rec.awaiting)) {
            return;
        }
        long delay = Math.max(5, rec.deadlineSeconds - time.nowSeconds() + 1);
        t.schedule(delay, () -> {
            try {
                resolvePending(bootSource.get(), PendingStore.AWAIT_REBOOT);
            } catch (Throwable e) {
                // the next launcher start resolves it
            }
        });
    }

    /** Sends the results that came due (a boot happened, a deadline passed). Call at every launcher start. */
    public int resolvePending(long bootCountNow) {
        return resolvePending(BootSnapshot.countOnly(bootCountNow));
    }

    public int resolvePending(BootSnapshot boot) {
        return resolvePending(boot, null);
    }

    private int resolvePending(BootSnapshot boot, String awaiting) {
        int n = 0;
        for (PendingStore.Due due : pending.resolve(boot, time.nowSeconds(), awaiting)) {
            PendingStore.Record rec = due.record;
            long durationMs = Math.max(0, time.nowSeconds() - rec.startedSeconds) * 1000;
            sink.emit(CommandEvents.pendingResult(rec, due.result, durationMs));
            n++;
        }
        if (awaiting == null) {
            for (PendingStore.Record rec : pending.all()) {
                scheduleDeadline(rec); // not due yet: look again at its deadline
            }
        }
        return n;
    }

    private CommandResult finish(CommandRequest r, CommandPolicy.Entry spec, long began, CommandResult res) {
        long durationMs = (System.nanoTime() - began) / 1_000_000;
        CommandEvent e = CommandEvents.result(r, res, durationMs);
        emit(spec, e.level, e);
        return res;
    }

    // A read-only command that worked is logcat only, so a polling player does not fill the server log
    private void emit(CommandPolicy.Entry spec, int level, CommandEvent e) {
        boolean quiet = spec != null && spec.readOnly && level != EventSink.WARN;
        sink.emit(quiet ? e.withLevel(EventSink.DEBUG) : e);
    }
}
