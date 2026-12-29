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

/**
 * What a handler returns: a final result, or "started, now waiting for the effect" (a reboot, for example). In the
 * second case the executor writes a {@link PendingStore.Record} to disk and the result is sent when the effect is seen,
 * also after the process died or the device rebooted.
 */
public final class CommandOutcome {
    public final CommandResult result;
    public final String awaiting;
    public final long anchor;
    public final long deadlineSeconds;
    /** Boot marker for a reboot (null when none), see {@link BootSnapshot}. */
    public final BootSnapshot marker;
    /**
     * Runs only after the pending record was written to disk (null when nothing is to run). A reboot starts here, so a
     * record that could not be kept never has a reboot behind it. An exception from it ends the command as FAILED and
     * removes the record.
     */
    public final Runnable afterRecord;

    private CommandOutcome(CommandResult result, String awaiting, long anchor, long deadlineSeconds) {
        this(result, awaiting, anchor, deadlineSeconds, null);
    }

    private CommandOutcome(CommandResult result, String awaiting, long anchor, long deadlineSeconds,
                           BootSnapshot marker) {
        this(result, awaiting, anchor, deadlineSeconds, marker, null);
    }

    private CommandOutcome(CommandResult result, String awaiting, long anchor, long deadlineSeconds,
                           BootSnapshot marker, Runnable afterRecord) {
        this.afterRecord = afterRecord;
        this.marker = marker;
        this.result = result;
        this.awaiting = awaiting;
        this.anchor = anchor;
        this.deadlineSeconds = deadlineSeconds;
    }

    public static CommandOutcome done(CommandResult result) {
        return new CommandOutcome(result, null, 0, 0);
    }

    /**
     * Wait for the next boot.
     *
     * @param bootCountNow  the boot count before the command (Settings.Global.BOOT_COUNT), -1 when unknown
     * @param deadlineSecs  UTC seconds after which "no boot" becomes FAILED (start + 300 for reboot)
     */
    public static CommandOutcome awaitingReboot(long bootCountNow, long deadlineSecs) {
        return new CommandOutcome(null, PendingStore.AWAIT_REBOOT, bootCountNow, deadlineSecs);
    }

    /**
     * Wait for the next boot, also when the ROM has no BOOT_COUNT: {@code marker} (taken just before the reboot call)
     * lets the boot be seen by uptime or boot epoch.
     */
    public static CommandOutcome awaitingReboot(BootSnapshot marker, long deadlineSecs) {
        return new CommandOutcome(null, PendingStore.AWAIT_REBOOT, marker.bootCount, deadlineSecs, marker);
    }

    /** The same wait, with {@code action} started only once the pending record is on disk. */
    public CommandOutcome thenAfterRecord(Runnable action) {
        return new CommandOutcome(result, awaiting, anchor, deadlineSeconds, marker, action);
    }

    /** Wait for an effect that only the handler's own code can judge; it must finish the command before the deadline. */
    public static CommandOutcome awaiting(String kind, long deadlineSecs) {
        return new CommandOutcome(null, kind, 0, deadlineSecs);
    }

    public boolean isPending() {
        return result == null;
    }
}
