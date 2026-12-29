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

import android.Manifest;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;

import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.adb.AdbSessionManager;
import com.hmdm.launcher.impressbox.adb.AdbSessionService;
import com.hmdm.launcher.impressbox.adb.KeeperThread;
import com.hmdm.launcher.impressbox.adb.PortStates;
import com.hmdm.launcher.impressbox.adb.OnOffSetting;
import com.hmdm.launcher.impressbox.shell.AdbPortProof;
import com.hmdm.launcher.impressbox.shell.AdbShell;
import com.hmdm.launcher.impressbox.shell.ShellPrivilege;
import com.hmdm.launcher.util.LegacyUtils;
import com.hmdm.launcher.util.RemoteLogger;
import com.hmdm.launcher.util.Utils;

import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Keeps ADB reachable on impressBox panels, so a technician (or the Writer) can always get in:
 * checked when the launcher process starts and then every few minutes, so ADB switched off in
 * Settings, or a "no_debugging_features" restriction from the server configuration, is undone.
 *
 * USB ADB: the device owner clears DISALLOW_DEBUGGING_FEATURES and sets adb_enabled (and the
 * developer options switch it depends on) back to 1.
 *
 * Remote ADB: the classic "adb connect ip:5555" listener (service.adb.tcp.port) is a system property
 * that no app can set, not even the device owner. The launcher checks whether adbd listens on 5555;
 * if not, on Android 11+ it turns on Wireless debugging (adb_wifi_enabled, needs pairing and Wi-Fi).
 * Every state change is reported to the server log.
 *
 * Launcher app setting "adb_mode" (keep | on_demand | off, default keep) chooses the policy, see AdbPolicy.
 * keep is everything described above. off and on_demand close ADB instead (adb_enabled = 0, wireless
 * debugging off, DISALLOW_DEBUGGING_FEATURES set) unless an open session exists (on_demand only; the session
 * itself comes with the adbSession command). Every mode state change is logged as one "adb_mode ..." line.
 *
 * Threads and locks: everything above runs on the one keeper thread (adb/KeeperThread, where the lock order is written
 * down). Other threads post work to it or wait for it with a timeout; the main thread never waits for it.
 *
 * Writing adb_enabled / development_settings_enabled / adb_wifi_enabled needs WRITE_SECURE_SETTINGS,
 * which the Writer grants during provisioning.
 */
public class AdbKeeper {

    private static final long CHECK_INTERVAL_MS = 5 * 60 * 1000;
    private static final int ADB_TCP_PORT = 5555;
    private static final int CONNECT_TIMEOUT_MS = 500;
    // Settings.Global.ADB_WIFI_ENABLED is hidden API (Android 11+)
    private static final String ADB_WIFI_ENABLED = "adb_wifi_enabled";

    /** How long a push thread waits for the keeper to apply the policy (the shell probe alone can take several seconds). */
    private static final long WAIT_FOR_KEEPER_MS = 20_000;

    private static final KeeperThread KEEPER = new KeeperThread("impressbox-adb",
            t -> Log.w(Const.LOG_TAG, "ADB: keeper task failed: " + t));
    private static boolean started;
    private static String lastState;
    private static String lastPolicyState;
    private static boolean firstCheck = true;
    private static volatile Context appContext;
    /** Serialises {@link #ensureLocked}. Only the keeper thread takes it (callers on other threads go through KEEPER), after no other lock. */
    private static final Object ENSURE_LOCK = new Object();
    private AdbKeeper() {}

    /** Checks now and then every CHECK_INTERVAL_MS, on the keeper thread. Safe to call more than once. */
    public static synchronized void start(Context context) {
        if (!BuildConfig.KEEP_ADB_ENABLED || started) {
            return;
        }
        started = true;
        final Context appContext = context.getApplicationContext();
        AdbKeeper.appContext = appContext;
        KEEPER.post(new Runnable() {
            @Override
            public void run() {
                try {
                    // Judge the saved session against the boot first: closed after a device boot, kept after a launcher restart
                    if (!AdbSessionService.get(appContext).manager().isRestored()) {
                        try {
                            AdbSessionService.get(appContext).manager().restore();
                        } catch (RuntimeException e) {
                            Log.w(Const.LOG_TAG, "ADB: cannot restore the session: " + e.getMessage());
                        }
                    }
                    ensureOnKeeper(appContext);
                } finally {
                    KEEPER.post(this, CHECK_INTERVAL_MS);
                }
            }
        }, 0);
    }

    /** Runs {@code work} on the keeper thread, later. Never blocks: for the main thread (HMDM answered or failed). */
    public static void postToKeeper(Runnable work) {
        KEEPER.post(work, 0);
    }

    /** The port adbd listens on over TCP (5555), 0 when it does not or the port is unproven. Blocking (local connect): not on the main thread. */
    public static int listeningTcpPort() {
        return portStateNow() == AdbPortProof.State.PROVEN ? ADB_TCP_PORT : 0;
    }

    /** Proven, answers-unproven or not listening (a PortStates wire name). Blocking: not on the main thread. For the status heartbeat. */
    public static String portStateName() {
        return PortStates.wireName(portStateNow());
    }

    private static AdbPortProof.State portStateNow() {
        Context c = appContext;
        return c == null ? AdbPortProof.State.CLOSED : portState(c);
    }

    /** End of the open on-demand ADB session (epoch ms), 0 = none. For the status heartbeat. */
    public static long sessionExpiresAtMs() {
        return AdbSessionService.currentExpiryMs();
    }

    /** Runs {@link #ensure} once on the keeper thread after {@code delayMs} (the end of a session). No effect before {@link #start}. Never blocks. */
    public static void scheduleEnsure(final Context context, long delayMs) {
        if (!started) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        KEEPER.post(new Runnable() {
            @Override
            public void run() {
                ensureOnKeeper(appContext);
            }
        }, Math.max(0, delayMs) + 500);
    }

    /**
     * Applies the on-demand ADB session now. The session itself (end time, kept on disk, closed at expiry and at boot)
     * belongs to adb/AdbSessionManager, which the keeper reads. Called by the manager after it changed the session, on a push
     * thread: waits (bounded) until the keeper thread applied it, so the adbSession answer reports what really happened.
     * Called from the keeper thread (the session ended inside a check) it does nothing: that check applies the policy next.
     */
    public static void setSession(Context context, long expiresAtMs) {
        if (KEEPER.onKeeperThread()) {
            return;
        }
        // the adbd port restriction is not run here: adbd only listens after observe(true) in AdbSessionManager.open, which
        // calls Device.afterAdbd() then
        // BARE safe mode did not start the keeper, and without it the session's expiry and checks would do nothing
        start(context);
        ensure(context);
    }

    /**
     * Applies the policy of the adb_mode setting: keep turns ADB back on where it was switched off, the others may close it.
     * Runs on the keeper thread and waits for it (at most WAIT_FOR_KEEPER_MS): never call from the main thread.
     */
    public static void ensure(final Context context) {
        if (!KEEPER.runAndWait(new Runnable() {
            @Override
            public void run() {
                ensureOnKeeper(context);
            }
        }, WAIT_FOR_KEEPER_MS)) {
            Log.w(Const.LOG_TAG, "ADB: the keeper did not finish in " + WAIT_FOR_KEEPER_MS + " ms");
        }
    }

    private static void ensureOnKeeper(Context context) {
        synchronized (ENSURE_LOCK) {
            ensureLocked(context);
        }
    }

    private static void ensureLocked(Context context) {
        if (!Utils.isDeviceOwner(context)) {
            return;
        }
        try {
            String modeSetting = null;
            try {
                modeSetting = ServerSettings.get(context, AdbPolicy.SETTING_MODE);
            } catch (Exception e) {
                Log.w(Const.LOG_TAG, "ADB: cannot read " + AdbPolicy.SETTING_MODE + ": " + e.getMessage());
            }
            // The on-demand session (end at expiry, mode or remote_shell changed) and the dead-man rule (HMDM silent 6 h)
            AdbSessionManager sessions = AdbSessionService.get(context).manager();
            boolean sessionJudged = sessions.isRestored();
            try {
                sessions.tick(modeSetting, AdbSessionService.get(context).setting(OnOffSetting.REMOTE_SHELL));
            } catch (RuntimeException e) {
                Log.w(Const.LOG_TAG, "ADB: session check failed: " + e.getMessage());
            }
            boolean deadMan = false;
            try {
                deadMan = sessions.deadMan(modeSetting, AdbSessionService.get(context).setting(OnOffSetting.ADB_DEADMAN));
            } catch (RuntimeException e) {
                Log.w(Const.LOG_TAG, "ADB: dead-man check failed: " + e.getMessage());
            }
            // a session not yet judged against the boot is ignored (safe default): the first check closes ADB
            AdbPolicy.Decision decision = AdbPolicy.decide(modeSetting, sessions.activeExpiryMs(), System.currentTimeMillis(),
                    firstCheck && !sessionJudged, deadMan, netguardNeedsAdb(context));
            firstCheck = false;
            if (!decision.adbOpen) {
                close(context, decision);
                return;
            }
            logPolicyState(context, decision, null);
            StringBuilder changed = new StringBuilder();
            DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName admin = LegacyUtils.getAdminComponentName(context);
            ContentResolver resolver = context.getContentResolver();
            boolean secureSettings = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                    == PackageManager.PERMISSION_GRANTED;

            // Debugging features must not be restricted, otherwise adbd stays off whatever the settings say
            UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
            if (um != null && um.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES)) {
                try {
                    dpm.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES);
                    changed.append(" debugging restriction cleared;");
                } catch (Exception e) {
                    Log.w(Const.LOG_TAG, "ADB: cannot clear DISALLOW_DEBUGGING_FEATURES: " + e.getMessage());
                }
            }

            // Turning developer options off also turns ADB off in Settings
            if (getGlobalInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED) != 1 && secureSettings) {
                if (putGlobalInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)) {
                    changed.append(" developer options on;");
                }
            }

            if (getGlobalInt(resolver, Settings.Global.ADB_ENABLED) != 1) {
                try {
                    dpm.setGlobalSetting(admin, Settings.Global.ADB_ENABLED, "1");
                } catch (Exception e) {
                    Log.w(Const.LOG_TAG, "ADB: setGlobalSetting(adb_enabled) failed: " + e.getMessage());
                }
                if (getGlobalInt(resolver, Settings.Global.ADB_ENABLED) != 1 && secureSettings) {
                    putGlobalInt(resolver, Settings.Global.ADB_ENABLED, 1);
                }
                changed.append(getGlobalInt(resolver, Settings.Global.ADB_ENABLED) == 1
                        ? " USB ADB on;" : " USB ADB could not be turned on;");
            }

            // Remote ADB
            String remote;
            AdbPortProof.State port = portState(context);
            if (port == AdbPortProof.State.PROVEN) {
                remote = "network ADB on port " + ADB_TCP_PORT;
            } else if (PortStates.mayEnableWireless(port, Build.VERSION.SDK_INT >= Build.VERSION_CODES.R, secureSettings)) {
                if (getGlobalInt(resolver, ADB_WIFI_ENABLED) != 1 && putGlobalInt(resolver, ADB_WIFI_ENABLED, 1)) {
                    changed.append(" wireless debugging on;");
                }
                remote = "no network ADB on port " + ADB_TCP_PORT
                        + (getGlobalInt(resolver, ADB_WIFI_ENABLED) == 1 ? ", wireless debugging on (needs pairing, Wi-Fi only)" : "");
            } else if (port == AdbPortProof.State.UNPROVEN) {
                // answers but unproven: wireless debugging is not switched on for it (no system notification on every run)
                remote = PortStates.describe(port, ADB_TCP_PORT);
            } else {
                remote = "no network ADB on port " + ADB_TCP_PORT + " (an app cannot enable it; use adb tcpip "
                        + ADB_TCP_PORT + " or the vendor setting)";
            }

            String state = "USB ADB " + (getGlobalInt(resolver, Settings.Global.ADB_ENABLED) == 1 ? "on" : "off")
                    + ", " + remote;
            if (changed.length() > 0) {
                RemoteLogger.log(context, Const.LOG_INFO, "ADB:" + changed + " now " + state);
            } else if (!state.equals(lastState)) {
                RemoteLogger.log(context, Const.LOG_INFO, "ADB: " + state);
            }
            lastState = state;
        } catch (Exception e) {
            Log.w(Const.LOG_TAG, "ADB check failed: " + e.getMessage());
        }
    }

    /** An Ethernet change waits for a restore that needs the local adbd (a guard record exists on disk). */
    private static boolean netguardNeedsAdb(Context context) {
        try {
            return new com.hmdm.launcher.impressbox.netguard.GuardStore(
                    com.hmdm.launcher.impressbox.netguard.NetGuardCommands.storeFile(context)).needsAdb();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Closes ADB for off and for on_demand without a session: restriction on, adb_enabled and wireless debugging off. */
    private static void close(Context context, AdbPolicy.Decision decision) {
        StringBuilder changed = new StringBuilder();
        DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = LegacyUtils.getAdminComponentName(context);
        ContentResolver resolver = context.getContentResolver();
        boolean secureSettings = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
        try {
            dpm.addUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES);
        } catch (Exception e) {
            Log.w(Const.LOG_TAG, "ADB: cannot set DISALLOW_DEBUGGING_FEATURES: " + e.getMessage());
            changed.append("restriction failed;");
        }
        if (getGlobalInt(resolver, Settings.Global.ADB_ENABLED) != 0) {
            try {
                dpm.setGlobalSetting(admin, Settings.Global.ADB_ENABLED, "0");
            } catch (Exception e) {
                Log.w(Const.LOG_TAG, "ADB: setGlobalSetting(adb_enabled=0) failed: " + e.getMessage());
            }
            if (getGlobalInt(resolver, Settings.Global.ADB_ENABLED) != 0 && secureSettings) {
                putGlobalInt(resolver, Settings.Global.ADB_ENABLED, 0);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && secureSettings
                && getGlobalInt(resolver, ADB_WIFI_ENABLED) != 0) {
            putGlobalInt(resolver, ADB_WIFI_ENABLED, 0);
        }
        boolean adbOn = getGlobalInt(resolver, Settings.Global.ADB_ENABLED) == 1;
        changed.append("USB ADB ").append(adbOn ? "STILL ON" : "off");
        logPolicyState(context, decision, changed.toString().trim());
    }

    /** The single place that logs adb_mode state changes (through RemoteLogger); P1.2/P1.3 turn it into a structured event. */
    private static synchronized void logPolicyState(Context context, AdbPolicy.Decision decision, String detail) {
        String key = decision.stateKey();
        if (key.equals(lastPolicyState)) {
            return;
        }
        boolean firstKeep = lastPolicyState == null && decision.mode == AdbPolicy.Mode.KEEP;
        lastPolicyState = key;
        if (firstKeep) {
            return; // default mode, nothing changed against today
        }
        RemoteLogger.log(context, Const.LOG_INFO, AdbPolicy.formatEvent(decision, detail));
    }

    private static int getGlobalInt(ContentResolver resolver, String name) {
        return Settings.Global.getInt(resolver, name, 0);
    }

    private static boolean putGlobalInt(ContentResolver resolver, String name, int value) {
        try {
            return Settings.Global.putInt(resolver, name, value);
        } catch (Exception e) {
            Log.w(Const.LOG_TAG, "ADB: cannot write " + name + ": " + e.getMessage());
            return false;
        }
    }

    /** A bare connect to the port is not enough (an app may listen there): adbd counts only after the peer proof of the shell package. */
    private static AdbPortProof.State portState(Context context) {
        ShellPrivilege privilege = ShellPrivilege.get(context);
        AdbShell shell = privilege.shell();
        // the keeper and the heartbeat run by themselves: without local_shell_auto there is no proof (unproven)
        return AdbPortProof.judge(isPortAccepting(ADB_TCP_PORT), () -> privilege.byItself(shell::probe),
                () -> privilege.byItself(shell::probeNow));
    }

    private static boolean isPortAccepting(int port) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                socket.close();
            } catch (Exception e) {
                // Ignore
            }
        }
    }
}
