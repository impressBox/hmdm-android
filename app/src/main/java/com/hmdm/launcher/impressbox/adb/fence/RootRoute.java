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

/** The {@code adb_root_route} setting: how the launcher gets root to load the rules. Default {@code none}. */
public enum RootRoute {
    NONE("none"), SU("su"), ADBD_ROOT("adbd_root");

    public final String wire;

    RootRoute(String wire) {
        this.wire = wire;
    }

    public static RootRoute parse(String value) {
        if (value != null) {
            String s = value.trim().toLowerCase(java.util.Locale.ROOT);
            for (RootRoute r : values()) {
                if (r.wire.equals(s)) {
                    return r;
                }
            }
        }
        return NONE;
    }
}
