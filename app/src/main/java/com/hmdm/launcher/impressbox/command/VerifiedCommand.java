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

/** A command that passed steps 1-8. The executor (step 9) takes it from here. */
public final class VerifiedCommand {
    public final String kid;
    public final String id;
    public final String device;
    public final String cmd;
    public final JsonNode args;
    public final long iat;
    public final long exp;
    public final String actor;

    VerifiedCommand(String kid, String id, String device, String cmd, JsonNode args, long iat, long exp,
                    String actor) {
        this.kid = kid;
        this.id = id;
        this.device = device;
        this.cmd = cmd;
        this.args = args;
        this.iat = iat;
        this.exp = exp;
        this.actor = actor;
    }
}
