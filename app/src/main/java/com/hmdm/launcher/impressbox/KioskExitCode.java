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
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.InputDevice;
import android.view.KeyEvent;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.json.ServerConfig;
import com.hmdm.launcher.pro.KioskController;
import com.hmdm.launcher.util.RemoteLogger;

/**
 * Leaving kiosk mode with a code typed on the remote control (default 9999).
 *
 * Key presses go to the app on screen (the player), so they are watched by the launcher's accessibility
 * service, which sees every key without consuming it. The digit keys of IR / Bluetooth remotes arrive as
 * KEYCODE_0..9 (some as NUMPAD_0..9) on practically every Android device; both are accepted.
 *
 * Typing the code does what the server's "exit kiosk" command does: kiosk mode is left and stays off (see
 * KioskSuspension) until the code is typed again, the kiosk app is opened from the desktop (KioskRelock), the
 * kiosk_exit_minutes timeout (default 30) or a restart. Every exit and return is written to the server log.
 *
 * Launcher app settings (server: Applications > launcher settings):
 * - kiosk_exit_code: the code, 4 to 16 digits (KioskExitCodeRule; anything else is off, and the reason is written
 *   to the server log); "off" or an empty value disables it (default BuildConfig.KIOSK_EXIT_CODE)
 * - log_key_codes: "true" writes every key code the device receives to the server log, to see what a new
 *   remote control sends
 */
public class KioskExitCode {

    /** Local broadcast handled by MainActivity: end the kiosk suspension (KioskSuspension) and go back to kiosk mode */
    public static final String ACTION_RESUME_KIOSK = "com.hmdm.launcher.impressbox.RESUME_KIOSK";
    /** Optional String extra of ACTION_RESUME_KIOSK: what ended the suspension, for the server log */
    public static final String EXTRA_RESUME_REASON = "reason";

    private static final String APP_SETTING_CODE = "kiosk_exit_code";
    private static final String APP_SETTING_LOG_KEYS = "log_key_codes";

    private static final KioskExitCodeMatcher matcher = new KioskExitCodeMatcher();
    // The last refused code reported to the server log (source and reason), so it is reported once, not per key
    private static String reportedRefusal = null;

    private KioskExitCode() {}

    /** True when the build can use the code; the accessibility service must then be on. */
    public static boolean isEnabledInBuild() {
        return !TextUtils.isEmpty(BuildConfig.KIOSK_EXIT_CODE);
    }

    /** Called by the accessibility service for every key; never consumes the key. */
    public static synchronized void onKeyEvent(Context context, KeyEvent event) {
        if (!isEnabledInBuild() || event == null) {
            return;
        }
        SettingsHelper settings = SettingsHelper.getInstance(context);
        if ("true".equalsIgnoreCase(ServerSettings.get(settings, context, APP_SETTING_LOG_KEYS))
                && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            InputDevice device = event.getDevice();
            RemoteLogger.log(context, Const.LOG_INFO, "Key: " + KeyEvent.keyCodeToString(event.getKeyCode())
                    + " (" + event.getKeyCode() + ", scan " + event.getScanCode() + ") from "
                    + (device != null ? device.getName() : "unknown device"));
        }

        if (event.getAction() != KeyEvent.ACTION_UP) {
            return;
        }
        char digit = digitOf(event.getKeyCode());
        if (digit == 0) {
            return;
        }
        String code = getCode(context);
        if (code == null) {
            return;
        }

        if (matcher.onDigit(digit, SystemClock.elapsedRealtime(), code)) {
            exitKiosk(context);
        }
    }

    private static void exitKiosk(Context context) {
        if (KioskSuspension.isActive()) {
            // Typed again while kiosk mode is off: back to kiosk mode
            // MainActivity logs whether the lock task really started
            RemoteLogger.log(context, Const.LOG_INFO, "Kiosk exit code typed again: resuming kiosk mode");
            LocalBroadcastManager.getInstance(context).sendBroadcast(new Intent(ACTION_RESUME_KIOSK));
            return;
        }
        ServerConfig config = SettingsHelper.getInstance(context).getConfig();
        boolean inKiosk = KioskController.isRunning(context) || (config != null && config.isKioskMode());
        if (!inKiosk) {
            return;
        }
        RemoteLogger.log(context, Const.LOG_INFO, "Exit kiosk by the code typed on the remote control");
        // Handled by MainActivity like the server's "exit kiosk" command
        LocalBroadcastManager.getInstance(context).sendBroadcast(new Intent(Const.ACTION_EXIT_KIOSK));
    }

    // The code from the launcher app settings, else the build default; null when off or refused by the rule
    private static String getCode(Context context) {
        String source = "launcher setting " + APP_SETTING_CODE;
        String raw = ServerSettings.get(context, APP_SETTING_CODE);
        if (raw == null) {
            source = "build default";
            raw = BuildConfig.KIOSK_EXIT_CODE;
        }
        String code = KioskExitCodeRule.normalize(raw);
        if (code == null) {
            return null;
        }
        String problem = KioskExitCodeRule.problem(code);
        if (problem != null) {
            String refusal = "Kiosk exit code from the " + source + " refused (" + problem + "): the code is off";
            if (!refusal.equals(reportedRefusal)) {
                reportedRefusal = refusal;
                RemoteLogger.log(context, Const.LOG_WARN, refusal);
            }
            return null;
        }
        reportedRefusal = null;
        return code;
    }

    private static char digitOf(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return (char) ('0' + keyCode - KeyEvent.KEYCODE_0);
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return (char) ('0' + keyCode - KeyEvent.KEYCODE_NUMPAD_0);
        }
        return 0;
    }
}
