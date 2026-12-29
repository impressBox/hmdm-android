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
/**
 * The L2 way to stop the player ({@code am force-stop} through the local ADB client). P3.7 provides the real one and
 * sets it with {@link PlayerCommands#setForceStopper}; until then no stopper is set and forceStop is NEEDS_PRIVILEGE.
 */
public interface ForceStopper {
    /** True when the shell level is reached right now. */
    boolean available();

    /** Stops the package, true when the command ran. */
    boolean forceStop(String pkg) throws Exception;
}
