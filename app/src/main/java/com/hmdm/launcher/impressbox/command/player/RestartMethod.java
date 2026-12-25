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

package com.hmdm.launcher.impressbox.command.player;

/** The ways to restart the player. Names are the values of the {@code method} argument. */
public enum RestartMethod {
    AUTO("auto"), HIDE("hide"), KILL_BACKGROUND("killBackground"), FORCE_STOP("forceStop");

    public final String wire;

    RestartMethod(String wire) {
        this.wire = wire;
    }

    public static RestartMethod parse(String s) {
        if (s == null) {
            return AUTO;
        }
        for (RestartMethod m : values()) {
            if (m.wire.equals(s)) {
                return m;
            }
        }
        return null;
    }
}
