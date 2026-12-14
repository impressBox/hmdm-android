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
package com.hmdm.launcher.impressbox.events;

/** Which of boot, push, periodic, manual a configuration sync was. Pure Java. */
public final class ConfigTrigger {

    /** A sync that starts this soon after a configUpdated push is the push's sync. */
    public static final long PUSH_WINDOW_MS = 120_000;

    private ConfigTrigger() {
    }

    /**
     * @param userInteraction  the sync was asked on screen
     * @param lastPushAtMs     when the last configUpdated push came (0 = never), on the same clock as nowMs
     * @param firstSyncOfProcess nothing was synced since this process started
     */
    public static String choose(boolean userInteraction, long lastPushAtMs, long nowMs, boolean firstSyncOfProcess) {
        if (userInteraction) {
            return "manual";
        }
        if (lastPushAtMs > 0 && nowMs - lastPushAtMs >= 0 && nowMs - lastPushAtMs <= PUSH_WINDOW_MS) {
            return "push";
        }
        return firstSyncOfProcess ? "boot" : "periodic";
    }
}
