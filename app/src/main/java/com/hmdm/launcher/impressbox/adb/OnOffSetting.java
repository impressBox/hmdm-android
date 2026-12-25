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

import java.util.Locale;

/** A launcher setting that is a switch: absent, empty or anything but on/true/1 is off. Pure Java. */
public final class OnOffSetting {

    /** HMDM configuration setting that gates {@code exec} and {@code adbSession} (docs/launcher-remote-commands.md). Default off. */
    public static final String REMOTE_SHELL = "remote_shell";
    /** Dead-man rule of PLAN D3: open ADB while HMDM has been silent for 6 hours. Default off. */
    public static final String ADB_DEADMAN = "adb_deadman";

    /**
     * Lets the launcher use its local ADB shell by itself: the level check of the heartbeat, the port proof of the ADB
     * keeper and the self-grant of DUMP and READ_LOGS. Default off.
     */
    public static final String LOCAL_SHELL_AUTO = "local_shell_auto";

    private OnOffSetting() {
    }

    public static boolean isOn(String value) {
        if (value == null) {
            return false;
        }
        String s = value.trim().toLowerCase(Locale.ROOT);
        return s.equals("on") || s.equals("true") || s.equals("1");
    }
}
