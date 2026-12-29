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
package com.hmdm.launcher.impressbox.status;

import com.hmdm.launcher.impressbox.ServerSettings;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.AdbKeeper;
import com.hmdm.launcher.impressbox.AdbPolicy;
import com.hmdm.launcher.impressbox.command.BuildKind;
import com.hmdm.launcher.impressbox.command.player.PlayerResolver;
import com.hmdm.launcher.impressbox.shell.AdbShell;
import com.hmdm.launcher.impressbox.shell.ShellPrivilege;
import com.hmdm.launcher.impressbox.shell.ShellRules;
import com.hmdm.launcher.impressbox.identity.PlayerDeviceIdProvider;
import com.hmdm.launcher.impressbox.vpn.VpnStatusSnapshot;
import com.hmdm.launcher.pro.ProUtils;
import com.hmdm.launcher.util.Utils;

import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Reads the device for the heartbeat. Every part is read on its own and a failure leaves that part out (null = unknown), so one
 * broken reading never costs the whole event. Blocking (a loopback connect, a file read): worker thread only.
 *
 * Where each value comes from:
 * - foregroundPackage, best effort: UsageStatsManager events when the launcher holds usage access; otherwise the launcher's own
 *   process importance (only "the launcher itself is in front" is known); otherwise absent. A normal app cannot see other apps' tasks.
 * - privilege level: "root" or "shell" when the launcher setting local_shell_auto is on and the launcher's local ADB client is
 *   accepted by adbd (P3.7, ShellPrivilege), else "owner"
 *   when the launcher is device owner, else "none"; permissions = the development permissions it holds (READ_LOGS, DUMP,
 *   WRITE_SECURE_SETTINGS, PACKAGE_USAGE_STATS).
 * - VPN: VpnStatusSnapshot (P2.1).
 */
final class StatusCollector {

    private static final String TAG = "StatusCollector";

    private StatusCollector() {
    }

    static StatusSnapshot collect(Context context, int queuePending) {
        StatusSnapshot s = new StatusSnapshot();
        s.buildKind = BuildKind.statusName(BuildConfig.COMMAND_BUILD_KIND);
        long nowMs = System.currentTimeMillis();
        s.uptimeMs = SystemClock.elapsedRealtime();
        s.bootEpoch = (nowMs - s.uptimeMs) / 1000;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
                int boots = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
                if (boots >= 0) {
                    s.bootCount = (long) boots;
                }
            }
        } catch (RuntimeException e) {
            warn("boot count", e);
        }
        try {
            s.deviceOwner = Utils.isDeviceOwner(context);
            s.level = s.deviceOwner ? "owner" : "none";
        } catch (RuntimeException e) {
            warn("device owner", e);
        }
        try {
            // P3.7: the local ADB client decides shell/root and runs the self-grant of READ_LOGS and DUMP, only with
            // local_shell_auto on; else the level stays owner/none and permissions lists what is already held
            ShellPrivilege shell = ShellPrivilege.get(context);
            AdbShell.Probe p = shell.byItself(shell::probe);
            String reached = p == null ? null : ShellRules.levelName(p.level);
            if (reached != null) {
                s.level = reached;
            }
            s.permissions = shell.heldPermissions();
        } catch (RuntimeException e) {
            warn("shell level", e);
        }
        try {
            s.deviceIdSource = PlayerDeviceIdProvider.source(context);
        } catch (RuntimeException e) {
            warn("deviceId source", e);
        }
        s.homePackage = homePackage(context);
        s.foregroundPackage = foregroundPackage(context);
        try {
            s.kiosk = ProUtils.isKioskModeRunning(context);
        } catch (RuntimeException e) {
            warn("kiosk", e);
        }
        s.player = player(context);
        s.vpn = VpnStatusSnapshot.current(context).toMap(); // never throws
        s.adb = adb(context);
        // P6.1: first aid; absent until the keeper has read the mode once, shown as off/observe/act afterwards
        s.firstAid = new StatusSnapshot.FirstAid();
        s.firstAid.mode = com.hmdm.launcher.impressbox.firstaid.FirstAidKeeper.mode();
        s.firstAid.restartsLastHour = com.hmdm.launcher.impressbox.firstaid.FirstAidKeeper.restartsLastHour();
        s.storage = storage();
        s.memory = memory(context);
        s.network = network(context);
        s.queue = new StatusSnapshot.Queue();
        s.queue.pending = queuePending;
        return s;
    }

    private static String homePackage(Context context) {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = context.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            return ri == null || ri.activityInfo == null ? null : ri.activityInfo.packageName;
        } catch (RuntimeException e) {
            warn("home", e);
            return null;
        }
    }

    private static String foregroundPackage(Context context) {
        try {
            AppOpsManager ops = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (ops != null && ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(),
                    context.getPackageName()) == AppOpsManager.MODE_ALLOWED) {
                UsageStatsManager usm = (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
                if (usm != null) {
                    long now = System.currentTimeMillis();
                    UsageEvents events = usm.queryEvents(now - 3600_000L, now);
                    UsageEvents.Event e = new UsageEvents.Event();
                    String top = null;
                    while (events.hasNextEvent()) {
                        events.getNextEvent(e);
                        int t = e.getEventType();
                        if (t == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                            top = e.getPackageName();
                        } else if (t == UsageEvents.Event.MOVE_TO_BACKGROUND && e.getPackageName().equals(top)) {
                            top = null;
                        }
                    }
                    if (top != null) {
                        return top;
                    }
                }
            }
            // Without usage access only our own process can be judged
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.RunningAppProcessInfo mine = new ActivityManager.RunningAppProcessInfo();
            ActivityManager.getMyMemoryState(mine);
            if (mine.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                return context.getPackageName();
            }
        } catch (RuntimeException e) {
            warn("foreground", e);
        }
        return null;
    }

    private static StatusSnapshot.Player player(Context context) {
        try {
            SettingsHelper settings = SettingsHelper.getInstance(context);
            String pkg = PlayerResolver.resolve(settings.getConfig() == null ? null : settings.getConfig().getMainApp(),
                    context.getPackageName());
            StatusSnapshot.Player p = new StatusSnapshot.Player();
            p.pkg = pkg;
            try {
                PackageInfo info = context.getPackageManager().getPackageInfo(pkg, 0);
                p.installed = true;
                p.version = info.versionName;
                p.enabled = info.applicationInfo != null && info.applicationInfo.enabled;
                if (info.applicationInfo != null && (info.applicationInfo.flags & ApplicationInfo.FLAG_STOPPED) != 0) {
                    p.running = false; // force-stopped: surely not running; "not stopped" proves nothing, so it stays unknown
                }
            } catch (PackageManager.NameNotFoundException e) {
                p.installed = false;
                p.enabled = false;
            }
            if (p.installed && p.running == null) {
                p.running = healthPort(); // the player's HealthServer on 127.0.0.1:3050; null when it does not answer is reported as false
            }
            return p;
        } catch (RuntimeException e) {
            warn("player", e);
            return null;
        }
    }

    // True when something listens on the player's health port; a refused connection means the JS side is not up
    private static Boolean healthPort() {
        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress("127.0.0.1", 3050), 500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static StatusSnapshot.Adb adb(Context context) {
        try {
            StatusSnapshot.Adb a = new StatusSnapshot.Adb();
            a.adbMode = AdbPolicy.parseMode(ServerSettings.get(context, AdbPolicy.SETTING_MODE)).value;
            a.adbEnabled = Settings.Global.getInt(context.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1;
            a.tcpPortState = AdbKeeper.portStateName();
            a.tcpPort = "proven".equals(a.tcpPortState) ? 5555 : 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                a.wirelessDebugging = Settings.Global.getInt(context.getContentResolver(), "adb_wifi_enabled", 0) == 1;
            }
            long expires = AdbKeeper.sessionExpiresAtMs();
            a.sessionOpen = expires > System.currentTimeMillis();
            if (a.sessionOpen) {
                a.expiresAt = expires / 1000;
            }
            a.publicKey = ShellPrivilege.get(context).publicKeyLine();
            // measured at most every 30 minutes (the exposure task shares the result); a probe never sends the key
            com.hmdm.launcher.impressbox.adb.AdbExposure.Report exposure =
                    com.hmdm.launcher.impressbox.adb.AdbExposureMonitor.get(context,
                            com.hmdm.launcher.impressbox.adb.AdbExposure.PERIOD_MS);
            if (exposure != null) {
                a.exposure = com.hmdm.launcher.impressbox.adb.AdbExposure.toMap(exposure);
            }
            a.fence = com.hmdm.launcher.impressbox.adb.fence.AndroidFence.get(context).snapshot();
            return a;
        } catch (RuntimeException e) {
            warn("adb", e);
            return null;
        }
    }

    private static StatusSnapshot.Storage storage() {
        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            StatusSnapshot.Storage st = new StatusSnapshot.Storage();
            st.freeBytes = fs.getAvailableBytes();
            st.totalBytes = fs.getTotalBytes();
            return st;
        } catch (RuntimeException e) {
            warn("storage", e);
            return null;
        }
    }

    private static StatusSnapshot.Memory memory(Context context) {
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            StatusSnapshot.Memory m = new StatusSnapshot.Memory();
            m.availBytes = mi.availMem;
            m.totalBytes = mi.totalMem;
            m.low = mi.lowMemory;
            return m;
        } catch (RuntimeException e) {
            warn("memory", e);
            return null;
        }
    }

    private static StatusSnapshot.Network network(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            StatusSnapshot.Network n = new StatusSnapshot.Network();
            Network active = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities caps = active == null ? null : cm.getNetworkCapabilities(active);
            if (caps == null) {
                n.type = "none";
                return n;
            }
            n.type = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "ethernet"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "cellular" : "none";
            n.validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            return n;
        } catch (RuntimeException e) {
            warn("network", e);
            return null;
        }
    }

    private static void warn(String part, RuntimeException e) {
        Log.w(Const.LOG_TAG, TAG + ": " + part + " not readable: " + e.getMessage());
    }
}
