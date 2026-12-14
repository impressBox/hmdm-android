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

package com.hmdm.launcher.impressbox.adb;

import com.hmdm.launcher.impressbox.AdbPolicy;

/**
 * Dead-man rule of PLAN D3: when HMDM has not answered for 6 hours, ADB opens (today's state) until HMDM answers again,
 * so an HMDM outage never leaves us without a way in. Only for adb_mode on_demand (keep is open anyway, off means off),
 * and only when the configuration switched it on (setting adb_deadman, default off). Pure Java.
 */
public final class DeadManRule {

    public static final long SILENCE_MS = 6L * 60 * 60 * 1000;
    /** 2024-01-01: a wall clock before this has not been set yet, so silence cannot be measured. */
    public static final long PLAUSIBLE_CLOCK_MS = 1704067200000L;

    private DeadManRule() {
    }

    /** True when ADB must be open for the dead-man rule. {@code lastContactMs} is the last time HMDM answered. */
    public static boolean active(boolean enabled, AdbPolicy.Mode mode, long lastContactMs, long nowMs) {
        if (!enabled || mode != AdbPolicy.Mode.ON_DEMAND) {
            return false;
        }
        if (nowMs < PLAUSIBLE_CLOCK_MS || lastContactMs < PLAUSIBLE_CLOCK_MS || lastContactMs > nowMs) {
            return false;
        }
        return nowMs - lastContactMs >= SILENCE_MS;
    }
}
