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
package com.hmdm.launcher.impressbox;

import android.content.Context;

import com.hmdm.launcher.helper.SettingsHelper;

/**
 * The one way the launcher reads its own gates and settings (remote_shell, adb_*, elk_*, wol_*, first_aid_*,
 * vpn*, kiosk exit code, hide list). The value is what the HMDM server configured; a value written locally
 * through the plugin API is never seen here.
 */
public final class ServerSettings {

    private ServerSettings() {
    }

    /** The server's value of a launcher setting, null when the server did not set it. */
    public static String get(Context context, String name) {
        return SettingsHelper.getInstance(context.getApplicationContext())
                .getServerAppSetting(context.getPackageName(), name);
    }

    /** Same, for code that already holds the SettingsHelper. */
    public static String get(SettingsHelper settings, Context context, String name) {
        return settings.getServerAppSetting(context.getPackageName(), name);
    }
}
