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

import com.hmdm.launcher.util.Utils;

/**
 * What this device can do for the executor. Only the owner level is real so far; L1 (pm-granted permissions) and L2/L3
 * (local ADB client) come with P3.6 and P3.7 and answer "not held" until then, so a command that needs them says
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
            default:
                return false;
        }
    }

    @Override
    public String reached() {
        return Utils.isDeviceOwner(context) ? "owner" : "none";
    }
}
