/*
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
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

package com.hmdm.launcher;

import android.app.Activity;
import android.app.Application;
import android.os.Build;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.FileInputStream;

import com.hmdm.launcher.impressbox.AdbKeeper;
import com.hmdm.launcher.impressbox.WakeOnLanKeeper;
import com.hmdm.launcher.impressbox.command.CommandRuntime;
import com.hmdm.launcher.impressbox.DeviceSetup;
import com.hmdm.launcher.impressbox.LauncherTicker;
import com.hmdm.launcher.impressbox.firstaid.FirstAidKeeper;
import com.hmdm.launcher.impressbox.safemode.SafeMode;
import com.hmdm.launcher.impressbox.safemode.SafeModeGuard;
import com.hmdm.launcher.impressbox.vpn.VpnKeeper;
import com.hmdm.launcher.impressbox.vpn.VpnTunnel;
import com.hmdm.launcher.ui.MainActivity;
import com.hmdm.launcher.util.RemoteLogger;

import com.jakewharton.picasso.OkHttp3Downloader;
import com.squareup.picasso.Picasso;

public class App extends Application {

    @Override
    public void onCreate() {
        super.onCreate();

        // impressBox: the ":vpn" process only runs the WireGuard tunnel (see VpnTunnel)
        if (isVpnProcess()) {
            VpnTunnel.initProcess(this);
            // impressBox: the adbd port restriction lives in the main process; ask it to look (no effect while adb_firewall is off)
            com.hmdm.launcher.impressbox.adb.fence.AndroidFence.pokeFromVpnProcess(this);
            return;
        }

        // impressBox: first thing in the main process, so that a crash of anything below is counted
        SafeMode.install(this);

        // impressBox: the server clock of the signed commands never goes back (state file, before the first HMDM answer)
        step("command clock", () -> CommandRuntime.attachClock(this));

        Picasso.Builder builder = new Picasso.Builder(this);
        builder.downloader(new OkHttp3Downloader(this,Integer.MAX_VALUE));
        Picasso built = builder.build();
        //built.setIndicatorsEnabled(true);
        //built.setLoggingEnabled(true);
        Picasso.setSingletonInstance(built);

        registerActivityLifecycleCallbacks(new ProvisioningHook());

        startModules();
        // impressBox: reports safe mode and tries the full start again later
        SafeMode.watch(this, this::retryModules);
    }

    private boolean recoveryStarted;

    /**
     * impressBox: starts our modules as far as the safe mode allows (SafeModeGuard). Called again on a retry, so each
     * part starts once. HMDM sync and push are upstream and run in every mode.
     * NORMAL: everything. SAFE (our modules crashed at start): only the ways to reach the box (ADB keeper with its port
     * restriction, VPN), the command results and network restore, the boot event and the status report; no Wake-on-LAN
     * keeper (the vendor switch stays set), no first aid, no device setup. BARE (SAFE crashed too): none of ours is
     * started here (an adbSession command still starts the ADB keeper).
     */
    private void startModules() {
        SafeModeGuard.Mode mode = SafeMode.mode();
        if (mode != SafeModeGuard.Mode.BARE && !recoveryStarted) {
            recoveryStarted = true;

            // impressBox: keep USB / network ADB on (checked now and every few minutes)
            step("ADB keeper", () -> AdbKeeper.start(this));

            // a task that dies on an Error is reported once per task and error class, and keeps its schedule
            step("ticker", () -> LauncherTicker.shared().setErrorListener((task, error) ->
                    RemoteLogger.log(this, Const.LOG_WARN, "IBTICKER task " + task + " failed: " + error)));
            // impressBox: adbd port restriction (setting adb_firewall, default off): one-minute tick and connectivity trigger
            step("ADB fence", () -> com.hmdm.launcher.impressbox.adb.fence.AndroidFence.startIn(this));
            step("ticker", () -> LauncherTicker.shared().start());

            // impressBox: send the results of remote commands that were waiting for a reboot or a restart
            step("pending commands", () ->
                    new Thread(() -> CommandRuntime.resolvePending(this), "impressbox-cmd-pending").start());

            // impressBox: launcher.boot event, once per device boot (P1.3); waits for the device number if needed
            step("boot event", () -> new Thread(() -> com.hmdm.launcher.impressbox.LauncherEvents.boot(this),
                    "impressbox-boot-event").start());

            // impressBox: remote-access WireGuard VPN (always-on, runs in the ":vpn" process)
            step("VPN keeper", () -> VpnKeeper.start(this));
        }
        if (mode == SafeModeGuard.Mode.NORMAL) {
            // impressBox: find the vendor's Wake-on-LAN switch and keep it on (checked now and every 30 minutes)
            step("Wake-on-LAN keeper", () -> WakeOnLanKeeper.start(this));

            // impressBox: first-aid reflexes and the other periodic checks run on one launcher-wide ticker
            // (not tied to the log pipeline: first aid works with ELK off)
            step("first aid", () -> FirstAidKeeper.start(this));
        }
    }

    // impressBox: the retry of normal mode, on the main thread (where device setup always runs)
    private void retryModules() {
        startModules();
        // Safe mode had switched device setup off. It runs here so that a crash in it fails the retry, and not in step():
        // its later callers do not catch either, so a caught error would count as recovered and crash again.
        DeviceSetup.apply(this);
    }

    // impressBox: one module that fails to start does not stop the others
    private void step(String name, Runnable start) {
        try {
            start.run();
        } catch (RuntimeException e) {
            try {
                RemoteLogger.log(this, Const.LOG_ERROR, "Start of " + name + " failed: "
                        + android.util.Log.getStackTraceString(e));
            } catch (RuntimeException ignored) {
                android.util.Log.e(Const.LOG_TAG, "Start of " + name + " failed", e);
            }
        }
    }

    /**
     * impressBox: picks up the provisioning extras the Writer passes with
     * "am start -n com.hmdm.launcher/.ui.MainActivity --es com.hmdm.DEVICE_ID ... --ez com.impressbox.LOCK_ROTATION ..."
     * and applies the device setup. onActivityCreated runs inside MainActivity's super.onCreate(),
     * i.e. before MainActivity decides whether it needs to ask for a device ID.
     */
    private static class ProvisioningHook implements ActivityLifecycleCallbacks {
        @Override
        public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
            if (activity instanceof MainActivity) {
                // Signage: the launcher wakes the screen itself and is never hidden behind the lock screen,
                // so nobody has to press a key (the Writer no longer sends KEYCODE_WAKEUP)
                DeviceSetup.wakeUp(activity);
                if (savedInstanceState == null) {
                    DeviceSetup.consumeProvisioningExtras(activity, activity.getIntent());
                    DeviceSetup.apply(activity);
                }
            }
        }
        @Override public void onActivityStarted(@NonNull Activity activity) {}
        // impressBox: any launcher screen other than the main one counts as an admin screen (first aid keeps out of the way)
        @Override public void onActivityResumed(@NonNull Activity activity) {
            com.hmdm.launcher.impressbox.AdminScreens.shared().resumed(activity, !(activity instanceof MainActivity));
        }
        @Override public void onActivityPaused(@NonNull Activity activity) {
            com.hmdm.launcher.impressbox.AdminScreens.shared().gone(activity);
        }
        @Override public void onActivityStopped(@NonNull Activity activity) {}
        @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {}
        @Override public void onActivityDestroyed(@NonNull Activity activity) {
            com.hmdm.launcher.impressbox.AdminScreens.shared().gone(activity);
        }
    }

    private static final String VPN_PROCESS_SUFFIX = ":vpn";

    private static boolean isVpnProcess() {
        String name = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            name = Application.getProcessName();
        } else {
            FileInputStream in = null;
            try {
                in = new FileInputStream("/proc/self/cmdline");
                byte[] buffer = new byte[256];
                int length = in.read(buffer);
                int end = 0;
                while (end < length && buffer[end] != 0) {
                    end++;
                }
                name = new String(buffer, 0, end);
            } catch (Exception e) {
                // Assume the main process
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Exception e) {
                        // Ignore
                    }
                }
            }
        }
        return name != null && name.endsWith(VPN_PROCESS_SUFFIX);
    }
}
