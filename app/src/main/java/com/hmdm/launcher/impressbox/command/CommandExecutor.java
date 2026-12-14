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
        CommandPolicy.Entry spec = CommandPolicy.get(r.cmd);
        if (spec == null || !(r.caller == CallerType.PUSH ? spec.push : spec.localApi)) {
            return finish(r, spec, CommandResult.of(CommandCode.UNKNOWN_COMMAND, "unknown command " + r.cmd));
        }
        CommandHandler handler = handlers.find(r.cmd);
        if (handler == null) {
            return finish(r, spec, CommandResult.of(CommandCode.UNSUPPORTED, r.cmd + " is not implemented in this launcher"));
        }
        if (env.sdk() < spec.minSdk) {
            return finish(r, spec, CommandResult.of(CommandCode.UNSUPPORTED,
                    r.cmd + " needs Android API " + spec.minSdk + ", this device has " + env.sdk()));
        }
        if (!env.has(spec.level)) {
            if (spec.level == CommandPolicy.Level.L0) {
                return finish(r, spec, CommandResult.of(CommandCode.NOT_DEVICE_OWNER, "the launcher is not the device owner"));
            }
            ObjectNode d = CommandResult.newData();
            d.put("needs", spec.level.name());
            d.put("has", env.reached());
            return finish(r, spec, new CommandResult(CommandCode.NEEDS_PRIVILEGE,
                    r.cmd + " needs " + spec.level + ", this device has " + env.reached(), d));
        }
        long now = time.nowSeconds();
        boolean exempt = CommandPolicy.limitExempt(r.cmd, r.args);
        long wait = exempt ? 0 : limits.tryAcquire(r.cmd, now);
        if (wait > 0) {
            ObjectNode d = CommandResult.newData();
            d.put("retryAfterSeconds", wait);
            return finish(r, spec, new CommandResult(CommandCode.RATE_LIMITED,
                    r.cmd + " limit used up, retry in " + wait + " s", d));
        }

        emit(spec, r, EventSink.INFO, CommandEvents.started(r));
        CommandOutcome outcome;
        try {
            outcome = handler.run(r);
        } catch (SecurityException e) {
            outcome = CommandOutcome.done(CommandResult.of(CommandCode.REFUSED, "the system refused: " + e.getMessage()));
        } catch (Exception e) {
            outcome = CommandOutcome.done(CommandResult.of(CommandCode.FAILED,
                    e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
        if (outcome == null) {
            outcome = CommandOutcome.done(CommandResult.of(CommandCode.FAILED, "the command gave no result"));
        }
        if (outcome.isPending()) {
            PendingStore.Record rec = new PendingStore.Record(r.id, r.cmd, r.actor, outcome.awaiting, outcome.anchor,
                    now, outcome.deadlineSeconds, outcome.marker == null ? -1 : outcome.marker.elapsedMs,
                    outcome.marker == null ? 0 : outcome.marker.wallMs);
            if (!pending.put(rec)) {
                // the result could not be promised after a reboot; say so now
                return finish(r, spec, CommandResult.of(CommandCode.FAILED, "could not keep the pending result on disk"));
            }
            return CommandResult.ok("started, the result follows when the effect is seen");
        }
        CommandResult res = outcome.result;
        if (res.isRefusal() && !exempt) {
            limits.refund(r.cmd, now);
        }
        return finish(r, spec, res);
    }

    /** Sends the results that came due (a boot happened, a deadline passed). Call at every launcher start. */
    public int resolvePending(long bootCountNow) {
        return resolvePending(BootSnapshot.countOnly(bootCountNow));
    }

    public int resolvePending(BootSnapshot boot) {
        int n = 0;
        for (PendingStore.Due due : pending.resolve(boot, time.nowSeconds())) {
            PendingStore.Record rec = due.record;
            sink.emit(due.result.code == CommandCode.OK ? EventSink.INFO : EventSink.WARN,
                    CommandEvents.result(rec.id, rec.cmd, rec.actor, null, due.result));
            n++;
        }
        return n;
    }

    private CommandResult finish(CommandRequest r, CommandPolicy.Entry spec, CommandResult res) {
        emit(spec, r, res.code == CommandCode.OK ? EventSink.INFO : EventSink.WARN, CommandEvents.result(r, res));
        return res;
    }

    // A read-only command that worked is logcat only, so a polling player does not fill the server log
    private void emit(CommandPolicy.Entry spec, CommandRequest r, int level, String line) {
        boolean quiet = spec != null && spec.readOnly && level != EventSink.WARN;
        sink.emit(quiet ? EventSink.DEBUG : level, line);
    }
}
