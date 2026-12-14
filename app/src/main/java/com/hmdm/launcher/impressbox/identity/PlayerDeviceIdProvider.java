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
package com.hmdm.launcher.impressbox.identity;

import android.annotation.SuppressLint;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.util.LegacyUtils;

/**
 * Computes the impress player's deviceId inside the launcher (P1.11), so every launcher event carries the key
 * manage uses to find logs. Call {@link #get(Context)} from the event builder / uploader (P1.2/P1.3):
 * {@code eventDocuments.setDeviceId(PlayerDeviceIdProvider.get(context))}. Null means "not computable yet"; events then go out without
 * deviceId, as before.
 *
 * Inputs are read only as far as the PLAYER can read them (see PlayerDeviceId.playerSeesMac / playerSeesSerial), otherwise the
 * launcher would hash something the player never sees and the IDs would differ:
 * - MAC: DevicePolicyManager.getWifiMacAddress(admin), device owner only (API 24+), the real wlan0 factory MAC, never the
 *   randomised per-network one and never an eth0 address. This is the value react-native-device-info gets from
 *   NetworkInterface("wlan0") on Android 9 and older. On Android 10+ the player gets none, so the launcher ignores it too.
 * - Serial: Build.getSerial() (API 26+, device owner may) or Build.SERIAL; the player has it only below API 26.
 * - Android ID: Settings.Secure.ANDROID_ID. Since Android 8 its value depends on the app's signing key: it equals the player's
 *   only when the player and the launcher are signed with the same key. Otherwise the computed ID is wrong on
 *   every box that ends up on this branch (all Android 10+); P5.2 (player tells the launcher its deviceId) is the cure.
 */
public final class PlayerDeviceIdProvider {

    private static final String TAG = "PlayerDeviceIdProvider";
    private static volatile PlayerDeviceId.Seed cached;

    private PlayerDeviceIdProvider() {}

    /** The player's deviceId as the launcher computes it, or null if no input is valid. */
    public static String get(Context context) {
        return PlayerDeviceId.deviceId(seed(context));
    }

    /** Which input the ID came from; null if none. For the status heartbeat ("deviceIdSource"), to spot the Android ID boxes. */
    public static PlayerDeviceId.Source source(Context context) {
        PlayerDeviceId.Seed s = seed(context);
        return s == null ? null : s.source;
    }

    private static PlayerDeviceId.Seed seed(Context context) {
        PlayerDeviceId.Seed s = cached;
        if (s != null) {
            return s;
        }
        int sdk = Build.VERSION.SDK_INT;
        String mac = PlayerDeviceId.playerSeesMac(sdk) ? readMac(context) : null;
        String serial = PlayerDeviceId.playerSeesSerial(sdk) ? readSerial() : null;
        s = PlayerDeviceId.seed(mac, serial, readAndroidId(context));
        if (s != null) {
            cached = s; // hardware inputs do not change; a null result is retried next time
            Log.i(Const.LOG_TAG, "Player deviceId computed from " + s.source);
        }
        return s;
    }

    @SuppressLint({"HardwareIds", "NewApi"})
    private static String readMac(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return null;
        }
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName admin = LegacyUtils.getAdminComponentName(context);
            return dpm.getWifiMacAddress(admin);
        } catch (Exception e) {
            Log.w(Const.LOG_TAG, TAG + ": MAC not readable: " + e.getMessage());
            return null;
        }
    }

    @SuppressLint({"HardwareIds", "MissingPermission", "NewApi"})
    private static String readSerial() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                return Build.getSerial();
            }
            return Build.SERIAL;
        } catch (Exception e) {
            Log.w(Const.LOG_TAG, TAG + ": serial not readable: " + e.getMessage());
            return null;
        }
    }

    @SuppressLint("HardwareIds")
    private static String readAndroidId(Context context) {
        try {
            return Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Exception e) {
            Log.w(Const.LOG_TAG, TAG + ": Android ID not readable: " + e.getMessage());
            return null;
        }
    }
}
