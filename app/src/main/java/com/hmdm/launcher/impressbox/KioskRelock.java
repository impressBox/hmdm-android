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
import android.content.Intent;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.json.ServerConfig;

/**
 * Kiosk mode comes back when a person opens the kiosk app from the launcher's desktop while kiosk mode is
 * suspended (KioskSuspension, after the code on the remote or the server's "exit kiosk"); KioskRelockRule decides.
 * The click happens with the launcher in front, so MainActivity can start the lock task (Android refuses
 * startLockTask() for a task that is not in front). Launcher app setting kiosk_relock_on_open=false turns it off.
 *
 * The other ways back stay: the code typed again, the kiosk_exit_minutes timeout, a restart.
 */
public final class KioskRelock {

    /** Reason passed with ACTION_RESUME_KIOSK; MainActivity opens the kiosk app itself if the lock does not start */
    public static final String REASON_DESKTOP = "the kiosk app opened from the desktop";

    private KioskRelock() {}

    /**
     * Called when an app is opened from the desktop. True when kiosk mode is being resumed instead: the caller must
     * not open the app itself (MainActivity opens it, locked or, if the lock fails, as usual).
     */
    public static boolean onDesktopLaunch(Context context, String pkg) {
        ServerConfig config = SettingsHelper.getInstance(context).getConfig();
        String kioskApp = config != null ? config.getMainApp() : null;
        boolean enabled = KioskRelockRule.isEnabled(ServerSettings.get(context, KioskRelockRule.APP_SETTING));
        if (!KioskRelockRule.relocksOnLaunch(KioskSuspension.isActive(), enabled, pkg, kioskApp,
                context.getPackageName())) {
            return false;
        }
        // MainActivity writes the outcome to the server log ("Kiosk suspension ended by <reason>; kiosk mode resumed
        // (lock task running)", or that the lock did not start)
        Intent intent = new Intent(KioskExitCode.ACTION_RESUME_KIOSK);
        intent.putExtra(KioskExitCode.EXTRA_RESUME_REASON, REASON_DESKTOP);
        // Delivered on the main thread right after this click, while MainActivity (the desktop) is still in front;
        // false (no receiver) lets the caller open the app as usual
        return LocalBroadcastManager.getInstance(context).sendBroadcast(intent);
    }
}
