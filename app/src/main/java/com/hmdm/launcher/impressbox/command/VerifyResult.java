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

/** Outcome of the verifier: either a verified command (code OK) or a refusal code with a short reason for the log. */
public final class VerifyResult {
    public final CommandCode code;
    /** Why, for the log. Never contains payload text after a failure in step 1 or 2. */
    public final String message;
    /** The step that refused, 1-8; 0 when accepted. */
    public final int step;
    /** Set only when code is OK. */
    public final VerifiedCommand command;
    /** Id, command and actor of a command refused in steps 4-8 (signed and well formed, so trusted); null before. */
    public final String id;
    public final String cmd;
    public final String actor;

    private VerifyResult(CommandCode code, String message, int step, VerifiedCommand command) {
        this(code, message, step, command, null, null, null);
    }

    private VerifyResult(CommandCode code, String message, int step, VerifiedCommand command, String id, String cmd,
                         String actor) {
        this.code = code;
        this.message = message;
        this.step = step;
        this.command = command;
        this.id = id;
        this.cmd = cmd;
        this.actor = actor;
    }

    /** The same refusal, with the identity of the command it was about (for the log). */
    VerifyResult about(String id, String cmd, String actor) {
        return new VerifyResult(code, message, step, command, id, cmd, actor);
    }

    static VerifyResult ok(VerifiedCommand command) {
        return new VerifyResult(CommandCode.OK, "accepted", 0, command);
    }

    static VerifyResult refuse(CommandCode code, int step, String message) {
        return new VerifyResult(code, message, step, null);
    }

    public boolean accepted() {
        return code == CommandCode.OK;
    }

    @Override
    public String toString() {
        return code + (step > 0 ? " (step " + step + ": " + message + ")" : "");
    }
}
