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

package com.hmdm.launcher.impressbox.command.diag;

import android.content.Context;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.impressbox.events.ElkUploader;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandOutcome;
import com.hmdm.launcher.impressbox.command.CommandRequest;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.command.HandlerRegistry;
import com.hmdm.launcher.util.RemoteLogger;

import java.util.Map;

/**
 * Android side of {@code collectDiag} (docs/launcher-remote-commands.md). The sections, the cap and the partial answer are
 * decided by the pure {@link DiagRunner}; this class reads the device, hands the text to the log pipeline as
 * launcher.diag.chunk events and answers with the per-section summary. Blocking: the push worker thread.
 */
public final class DiagCommands {

    private DiagCommands() {
    }

    public static void register(Context context, HandlerRegistry registry) {
        final Context app = context.getApplicationContext();
        registry.register("collectDiag", r -> collect(app, r));
    }

    static CommandOutcome collect(Context context, CommandRequest r) {
        if (!ElkLog.isConfigured()) {
            return CommandOutcome.done(CommandResult.of(CommandCode.FAILED,
                    "this build has no log server address, so there is nowhere to send the output"));
        }
        DiagPlan plan = DiagPlan.fromArgs(r.args);
        RemoteLogger.log(context, Const.LOG_INFO, "IBCMD collectDiag by " + r.actor + " sections=" + plan.sections);
        DiagOutput out = DiagRunner.run(plan, new AndroidDiagSource(context), DiagLimits.MAX_TOTAL_BYTES);
        Map<String, int[]> counts = null;
        if (out.sentCount() > 0) {
            counts = ElkLog.diag(context, r.id, r.cmd, r.actor, out.texts(), out.truncated());
            if (counts == null) {
                return CommandOutcome.done(CommandResult.of(CommandCode.FAILED,
                        "the log pipeline is off (elk_enabled), the output was not sent"));
            }
        }
        if (counts != null && counts.containsKey(ElkUploader.DIAG_TIMED_OUT)) {
            ObjectNode late = out.resultData(r.id, null);
            return CommandOutcome.done(new CommandResult(CommandCode.FAILED,
                    "timed out waiting for the log uploader; the output may still arrive (diag id " + r.id + ")", late));
        }
        ObjectNode data = out.resultData(r.id, counts);
        int queued = counts == null ? 0 : counts.size();
        String message = queued + " of " + out.sections.size() + " sections sent"
                + (out.missingPermissions.isEmpty() ? "" : "; missing permissions: " + out.missingPermissions);
        if (queued > 0) {
            return CommandOutcome.done(new CommandResult(CommandCode.OK, message, data));
        }
        CommandCode code = out.missingPermissions.isEmpty() ? CommandCode.FAILED : CommandCode.NEEDS_PRIVILEGE;
        return CommandOutcome.done(new CommandResult(code, "no section could be read; " + message, data));
    }
}
