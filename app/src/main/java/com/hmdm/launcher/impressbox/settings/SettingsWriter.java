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
package com.hmdm.launcher.impressbox.settings;

import android.Manifest;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.util.LegacyUtils;
import com.hmdm.launcher.util.Utils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Android side of {@link SettingsAllowList}: reads the device's capabilities, writes an allowed value along the routes
 * of the decision, and reports refusals as events. Nothing is written without a decision that says ALLOW.
 */
public final class SettingsWriter {

    private static final Set<String> reported = new HashSet<>();

    private SettingsWriter() {}

    public static SettingsAllowList.Caps caps(Context context) {
        boolean secure = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
        boolean system = false;
        try {
            system = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Settings.System.canWrite(context);
        } catch (RuntimeException ignored) {
            // treated as "cannot"
        }
        return new SettingsAllowList.Caps(Build.VERSION.SDK_INT, Utils.isDeviceOwner(context), secure, system);
    }

    /** The current value, null when not set or not readable. */
    public static String read(Context context, String ns, String key) {
        try {
            switch (ns) {
                case SettingsAllowList.LAUNCHER:
                    return SettingsHelper.getInstance(context).getAppPreference(context.getPackageName(), key);
                case SettingsAllowList.GLOBAL:
                    return Settings.Global.getString(context.getContentResolver(), key);
                case SettingsAllowList.SECURE:
                    return Settings.Secure.getString(context.getContentResolver(), key);
                default:
                    return Settings.System.getString(context.getContentResolver(), key);
            }
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Writes an allowed decision, trying its routes in order. True when the value reads back. */
    public static boolean write(Context context, SettingsAllowList.Decision d) {
        if (!d.allowed()) {
            return false;
        }
        for (SettingsAllowList.Route route : d.routes) {
            try {
                put(context, route, d);
            } catch (Exception e) {
                // the owner API throws SecurityException for keys it does not allow: try the next route
                Log.d(Const.LOG_TAG, "settings: " + route + " " + d.namespace + ":" + d.key + ": " + e.getMessage());
            }
            if (d.value.equals(read(context, d.namespace, d.key))) {
                return true;
            }
        }
        return false;
    }

    private static void put(Context context, SettingsAllowList.Route route, SettingsAllowList.Decision d) {
        android.content.ContentResolver resolver = context.getContentResolver();
        switch (route) {
            case LAUNCHER_PREFERENCE:
                SettingsHelper.getInstance(context).setAppPreference(context.getPackageName(), d.key, d.value);
                break;
            case DEVICE_OWNER_API: {
                DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
                ComponentName admin = LegacyUtils.getAdminComponentName(context);
                if (SettingsAllowList.GLOBAL.equals(d.namespace)) {
                    dpm.setGlobalSetting(admin, d.key, d.value);
                } else if (SettingsAllowList.SECURE.equals(d.namespace)) {
                    dpm.setSecureSetting(admin, d.key, d.value);
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    dpm.setSystemSetting(admin, d.key, d.value);
                }
                break;
            }
            default:
                // WRITE_SECURE_SETTINGS and WRITE_SETTINGS both end in the Settings provider
                if (SettingsAllowList.GLOBAL.equals(d.namespace)) {
                    Settings.Global.putString(resolver, d.key, d.value);
                } else if (SettingsAllowList.SECURE.equals(d.namespace)) {
                    Settings.Secure.putString(resolver, d.key, d.value);
                } else {
                    Settings.System.putString(resolver, d.key, d.value);
                }
        }
    }

    /**
     * Logs a refusal as the event launcher.settings.refused (and the plain log line). The wol feature runs every
     * 30 minutes, so the same refusal of the same source is reported once until the launcher restarts.
     */
    public static void reportRefusal(Context context, SettingsAllowList.Source source,
                                     SettingsAllowList.Decision d, String cmdId, String actor) {
        if (source == SettingsAllowList.Source.WOL) {
            String id = d.verdict + "/" + d.namespace + ":" + d.key;
            synchronized (reported) {
                if (!reported.add(id)) {
                    return;
                }
            }
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("v", 1);
        payload.put("source", source == SettingsAllowList.Source.WOL ? "wol" : "command");
        payload.put("namespace", d.namespace);
        payload.put("key", d.key);
        payload.put("verdict", d.verdict.name());
        payload.put("reason", d.reason);
        if (cmdId != null) {
            payload.put("cmdId", cmdId);
        }
        if (actor != null) {
            payload.put("actor", actor);
        }
        ElkLog.event(context, "launcher.settings.refused", "warn",
                "Setting refused: " + d.namespace + ":" + d.key + " (" + d.reason + ")", payload);
    }
}
