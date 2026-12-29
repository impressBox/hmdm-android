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
 * What {@code startPlayer} does for a given state. It never installs: a missing or disabled package is FAILED with
 * {@code data.installed} / {@code data.enabled}. A hidden package is unhidden first. A player that already answers and
 * is in front is left alone ({@code alreadyRunning}).
 */
public final class StartPlan {

    public enum Action { FAIL_NOT_INSTALLED, FAIL_DISABLED, ALREADY_RUNNING, LAUNCH }

    public final Action action;
    public final boolean unhideFirst;

    private StartPlan(Action action, boolean unhideFirst) {
        this.action = action;
        this.unhideFirst = unhideFirst;
    }

    public static StartPlan of(PlayerState s) {
        // a hidden package reports "not installed" to some queries, so it is judged by the hidden flag first
        if (!s.installed && !s.hidden) {
            return new StartPlan(Action.FAIL_NOT_INSTALLED, false);
        }
        if (!s.enabled) {
            return new StartPlan(Action.FAIL_DISABLED, false);
        }
        if (s.hidden) {
            return new StartPlan(Action.LAUNCH, true);
        }
        if (s.healthy && s.foreground) {
            return new StartPlan(Action.ALREADY_RUNNING, false);
        }
        return new StartPlan(Action.LAUNCH, false);
    }
}
