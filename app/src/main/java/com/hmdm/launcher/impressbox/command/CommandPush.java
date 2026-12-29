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

import android.content.Context;

import com.hmdm.launcher.helper.SettingsHelper;

/**
 * Entry of the signed remote command: the push of type {@value #MESSAGE_TYPE} (docs/launcher-remote-commands.md).
 * Verifier (steps 1-8), then the executor shared with the local API. Blocking: call it from a worker thread.
 */
public final class CommandPush {

    public static final String MESSAGE_TYPE = "impressbox.cmd";

    private CommandPush() {
    }

    public static void handle(Context context, String payload) {
        try {
            handleOne(context, payload);
        } catch (Throwable e) {
            // one command, even a failing one (an Error too), must not end the push worker
            android.util.Log.e(com.hmdm.launcher.Const.LOG_TAG, "IBCMD push handling failed: " + e);
        }
    }

    private static void handleOne(Context context, String payload) {
        CommandRuntime rt = CommandRuntime.get(context);
        String deviceNumber = SettingsHelper.getInstance(context).getDeviceId();
        VerifyResult v = rt.verifier.verify(payload, deviceNumber);
        String kid = CommandEvents.kidOf(payload);
        if (!v.accepted()) {
            if (v.step >= 1 && v.step <= 2) {
                // nothing of the payload is trusted: key id, length and hash only, at most 10 per hour
                if (rt.refusalLimiter.allow(CommandRuntime.CLOCK.nowSeconds())) {
                    rt.sink.emit(CommandEvents.rejected(payload, kid, v.step, rt.refusalLimiter.takeSuppressed()));
                }
            } else {
                rt.sink.emit(CommandEvents.receivedRefused(v, kid));
            }
            return;
        }
        CommandRequest request = CommandRequest.of(v.command);
        rt.sink.emit(CommandEvents.received(request, v.command));
        rt.executor.execute(request, rt.pushHandlers);
    }
}
