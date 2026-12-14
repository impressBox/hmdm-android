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

import android.content.Context;
import android.os.Build;

import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.shell.AdbShell;
import com.hmdm.launcher.impressbox.shell.ShellPrivilege;
import com.hmdm.launcher.impressbox.shell.ShellRules;
import com.hmdm.launcher.util.Utils;

/**
 * What this device can do for the executor. L0 is the device owner, L2/L3 the local ADB client (P3.7, impressbox/shell).
 * L1 (pm-granted permissions) comes with P3.6 and answers "not held" until then, so a command that needs them says
 * NEEDS_PRIVILEGE instead of trying.
 */
final class AndroidDeviceEnv implements DeviceEnv {

    private final Context context;

    AndroidDeviceEnv(Context context) {
        this.context = context;
    }

    @Override
    public int sdk() {
        return Build.VERSION.SDK_INT;
    }

    @Override
    public boolean has(CommandPolicy.Level level) {
        switch (level) {
            case NONE:
                return true;
            case L0:
                return Utils.isDeviceOwner(context);
            case L2:
                // P3.7: the local ADB client is accepted by adbd (shell or root)
                return ShellPrivilege.get(context).level() != AdbShell.Level.NONE;
            case L3:
                return ShellPrivilege.get(context).level() == AdbShell.Level.ROOT;
            default:
                return false;
        }
    }

    @Override
    public String reached() {
        String shell = ShellRules.levelName(ShellPrivilege.get(context).level());
        if (shell != null) {
            return shell;
        }
        return Utils.isDeviceOwner(context) ? "owner" : "none";
    }

    @Override
    public CommandResult gate(String cmd) {
        // P3.7: exec needs remote_shell on in the HMDM configuration
        return ShellRules.gate(cmd, SettingsHelper.getInstance(context)
                .getAppPreference(context.getPackageName(), ShellRules.SETTING_REMOTE_SHELL));
    }
}
