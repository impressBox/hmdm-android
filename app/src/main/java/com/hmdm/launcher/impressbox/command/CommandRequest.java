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

import com.fasterxml.jackson.databind.JsonNode;

/** One command to run, whoever asked. {@code args} is an object ({} when none). */
public final class CommandRequest {
    public final String id;
    public final String cmd;
    public final JsonNode args;
    public final String actor;
    public final CallerType caller;

    public CommandRequest(String id, String cmd, JsonNode args, String actor, CallerType caller) {
        this.id = id;
        this.cmd = cmd;
        this.args = args;
        this.actor = actor;
        this.caller = caller;
    }

    public static CommandRequest of(VerifiedCommand c) {
        return new CommandRequest(c.id, c.cmd, c.args, c.actor, CallerType.PUSH);
    }
}
