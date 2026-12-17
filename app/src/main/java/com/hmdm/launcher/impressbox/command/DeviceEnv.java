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

/** What the device can do right now: the executor asks, the Android glue answers. */
public interface DeviceEnv {
    int sdk();

    /** True when the device has this level. NONE is always true. */
    boolean has(CommandPolicy.Level level);

    /** The level reached, for {@code data.has}: none, owner, shell or root. */
    String reached();

    /**
     * A refusal that comes before the privilege check (a configuration switch that is off), null when the command may go
     * on. Default: none.
     */
    default CommandResult gate(String cmd) {
        return null;
    }
}
