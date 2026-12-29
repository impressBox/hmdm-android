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

/** What the launcher knows about the player package right now. */
public final class PlayerState {
    public final boolean installed;
    public final boolean enabled;
    public final boolean hidden;
    public final boolean healthy;
    public final boolean foreground;

    public PlayerState(boolean installed, boolean enabled, boolean hidden, boolean healthy, boolean foreground) {
        this.installed = installed;
        this.enabled = enabled;
        this.hidden = hidden;
        this.healthy = healthy;
        this.foreground = foreground;
    }
}
