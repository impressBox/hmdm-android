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
package com.hmdm.launcher.impressbox.adb.fence;

/** The {@code adb_firewall} setting: {@code off} (default), {@code watch} (nothing refused, only logged) or {@code on}. */
public enum FenceMode {
    OFF, WATCH, ON;

    public static FenceMode parse(String value) {
        if (value == null) {
            return OFF;
        }
        switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "watch":
                return WATCH;
            case "on":
                return ON;
            default:
                return OFF;
        }
    }
}
