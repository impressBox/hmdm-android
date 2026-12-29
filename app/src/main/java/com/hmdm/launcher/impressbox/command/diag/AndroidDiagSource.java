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

package com.hmdm.launcher.impressbox.command.diag;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.app.AppOpsManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.ProxyInfo;
import android.net.RouteInfo;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;

import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.command.ProcessGuard;
import com.hmdm.launcher.impressbox.command.player.PlayerResolver;
import com.hmdm.launcher.json.ServerConfig;
import com.hmdm.launcher.util.LegacyUtils;
import com.hmdm.launcher.util.Utils;

import java.io.File;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/**
 * Reads the device for collectDiag. Every reader is separate and may throw; {@link DiagRunner} turns that into one
 * failed section. Blocking (logcat process, file walk): command worker thread only. Nothing here asks for a permission.
 */
final class AndroidDiagSource implements DiagSource {

    private static final int EXIT_RECORDS = 16;
    private static final int LOGCAT_READ_CAP = 8 * 1024 * 1024;
    private static final long LOGCAT_TIMEOUT_S = 20;
    private static final long STORAGE_BUDGET_MS = 8000;
    private static final int STORAGE_MAX_FILES = 60_000;
    private static final int STORAGE_TOP = 15;
    private static final String[] WATCHED = {"READ_LOGS", "DUMP", "WRITE_SECURE_SETTINGS", "SYSTEM_ALERT_WINDOW",
            "PACKAGE_USAGE_STATS"};

    private final Context context;
    private final String playerPkg;

    AndroidDiagSource(Context context) {
        this.context = context;
        ServerConfig config = SettingsHelper.getInstance(context).getConfig();
        this.playerPkg = PlayerResolver.resolve(config == null ? null : config.getMainApp(), context.getPackageName());
    }

    @Override
    public int sdk() {
        return Build.VERSION.SDK_INT;
    }

    @Override
    public boolean holds(String permission) {
        return context.checkSelfPermission("android.permission." + permission) == PackageManager.PERMISSION_GRANTED;
    }

    // ---- status

    @Override
    public String status() {
        StringBuilder sb = new StringBuilder();
        sb.append("launcher: ").append(context.getPackageName()).append(' ').append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        sb.append("deviceOwner: ").append(Utils.isDeviceOwner(context) ? "yes" : "no").append('\n');
        sb.append("android: ").append(Build.VERSION.RELEASE).append(" (sdk ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" / ")
                .append(Build.DEVICE).append('\n');
        sb.append("fingerprint: ").append(Build.FINGERPRINT).append('\n');
        long up = SystemClock.elapsedRealtime();
        sb.append("uptimeSec: ").append(up / 1000).append('\n');
        sb.append("bootEpoch: ").append((System.currentTimeMillis() - up) / 1000).append('\n');
        sb.append("timeZone: ").append(TimeZone.getDefault().getID()).append('\n');
        sb.append("player: ").append(playerPkg).append('\n');
        return sb.toString();
    }

    // ---- packages

    @Override
    public String packages() {
        List<DiagText.PackageFacts> list = new ArrayList<>();
        list.add(packageFacts("launcher", context.getPackageName()));
        if (!playerPkg.equals(context.getPackageName())) {
            list.add(packageFacts("player", playerPkg));
        }
        return DiagText.packages(list);
    }

    private DiagText.PackageFacts packageFacts(String role, String pkg) {
        DiagText.PackageFacts f = new DiagText.PackageFacts();
        f.role = role;
        f.pkg = pkg;
        PackageManager pm = context.getPackageManager();
        try {
            // MATCH_UNINSTALLED_PACKAGES also returns a package the owner has hidden (it counts as uninstalled)
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES);
            f.installed = pi.applicationInfo == null || (pi.applicationInfo.flags & ApplicationInfo.FLAG_INSTALLED) != 0;
            f.versionName = pi.versionName;
            f.versionCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? pi.getLongVersionCode() : pi.versionCode;
            f.firstInstallMs = pi.firstInstallTime;
            f.lastUpdateMs = pi.lastUpdateTime;
            ApplicationInfo ai = pi.applicationInfo;
            if (ai != null) {
                f.uid = ai.uid;
                f.stopped = (ai.flags & ApplicationInfo.FLAG_STOPPED) != 0;
                f.suspended = (ai.flags & ApplicationInfo.FLAG_SUSPENDED) != 0;
            }
        } catch (PackageManager.NameNotFoundException e) {
            f.installed = false;
            return f;
        }
        int setting;
        try {
            setting = pm.getApplicationEnabledSetting(pkg);
        } catch (IllegalArgumentException e) {
            setting = -1;
        }
        switch (setting) {
            case PackageManager.COMPONENT_ENABLED_STATE_DEFAULT:
                f.enabledState = "default";
                break;
            case PackageManager.COMPONENT_ENABLED_STATE_ENABLED:
                f.enabledState = "enabled";
                break;
            case PackageManager.COMPONENT_ENABLED_STATE_DISABLED:
                f.enabledState = "disabled";
                break;
            case PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER:
                f.enabledState = "disabledUser";
                break;
            case PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED:
                f.enabledState = "disabledUntilUsed";
                break;
            default:
                f.enabledState = "unknown";
        }
        DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm != null && Utils.isDeviceOwner(context)) {
            try {
                ComponentName admin = LegacyUtils.getAdminComponentName(context);
                f.hidden = dpm.isApplicationHidden(admin, pkg);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    f.suspended = dpm.isPackageSuspended(admin, pkg);
                }
                if (Boolean.TRUE.equals(f.hidden)) {
                    f.installed = true; // hidden counts as uninstalled for the package manager
                }
            } catch (RuntimeException | PackageManager.NameNotFoundException ignored) {
                // stays unknown
            }
        }
        return f;
    }

    // ---- storage

    @Override
    public String storage() {
        List<DiagText.VolumeFacts> volumes = new ArrayList<>();
        addVolume(volumes, "data", context.getFilesDir());
        File ext = Environment.getExternalStorageDirectory();
        if (ext != null) {
            addVolume(volumes, "external", ext);
        }
        final long start = SystemClock.elapsedRealtime();
        StorageScan scan = new StorageScan(new StorageScan.Clock() {
            @Override
            public long nowMs() {
                return SystemClock.elapsedRealtime();
            }
        }, STORAGE_BUDGET_MS, STORAGE_MAX_FILES);
        List<DiagText.FolderSize> folders = new ArrayList<>();
        File data = context.getFilesDir().getParentFile();
        if (data != null) {
            folders.addAll(scan.childSizes(data));
        }
        if (ext != null) {
            folders.addAll(scan.childSizes(ext));
        }
        File[] extApp = context.getExternalFilesDirs(null);
        if (extApp != null) {
            for (File d : extApp) {
                if (d != null) {
                    folders.addAll(scan.childSizes(d));
                }
            }
        }
        return DiagText.storage(volumes, folders, STORAGE_TOP) + "scan took " + (SystemClock.elapsedRealtime() - start)
                + " ms\n";
    }

    private static void addVolume(List<DiagText.VolumeFacts> out, String name, File dir) {
        try {
            StatFs fs = new StatFs(dir.getPath());
            DiagText.VolumeFacts v = new DiagText.VolumeFacts();
            v.name = name;
            v.path = dir.getPath();
            v.totalBytes = fs.getTotalBytes();
            v.freeBytes = fs.getAvailableBytes();
            out.add(v);
        } catch (RuntimeException ignored) {
            // a path the launcher cannot stat is left out
        }
    }

    // ---- network

    @Override
    public String network() throws Exception {
        DiagText.NetworkFacts n = new DiagText.NetworkFacts();
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network active = cm == null ? null : cm.getActiveNetwork();
        if (active != null) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps != null) {
                n.activeTransport = transport(caps);
                n.validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            }
            LinkProperties lp = cm.getLinkProperties(active);
            if (lp != null) {
                n.activeInterface = lp.getInterfaceName();
                for (RouteInfo r : lp.getRoutes()) {
                    if (r.isDefaultRoute()) {
                        n.defaultRoute = (r.getGateway() == null ? "-" : r.getGateway().getHostAddress()) + " via "
                                + r.getInterface();
                        break;
                    }
                }
                for (InetAddress d : lp.getDnsServers()) {
                    n.dns.add(d.getHostAddress());
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    n.privateDnsHost = lp.getPrivateDnsServerName();
                }
                ProxyInfo p = lp.getHttpProxy();
                if (p != null) {
                    n.proxy = p.getHost() + ":" + p.getPort();
                }
            }
        }
        if (n.proxy == null) {
            n.proxy = Settings.Global.getString(context.getContentResolver(), Settings.Global.HTTP_PROXY);
        }
        String mode = Settings.Global.getString(context.getContentResolver(), "private_dns_mode");
        n.privateDnsMode = mode == null ? "unknown" : mode;
        if (n.privateDnsHost == null) {
            n.privateDnsHost = Settings.Global.getString(context.getContentResolver(), "private_dns_specifier");
        }
        List<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces() == null ? new ArrayList<NetworkInterface>()
                : Collections.list(NetworkInterface.getNetworkInterfaces());
        for (NetworkInterface ni : ifs) {
            DiagText.InterfaceFacts f = new DiagText.InterfaceFacts();
            f.name = ni.getName();
            f.up = ni.isUp();
            f.mtu = ni.getMTU();
            for (InterfaceAddress a : ni.getInterfaceAddresses()) {
                f.addresses.add(a.getAddress().getHostAddress() + "/" + a.getNetworkPrefixLength());
            }
            n.interfaces.add(f);
        }
        return DiagText.network(n);
    }

    private static String transport(NetworkCapabilities c) {
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            return "ethernet";
        }
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            return "wifi";
        }
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            return "cellular";
        }
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            return "vpn";
        }
        return "other";
    }

    // ---- permissions

    @Override
    public String permissions() {
        List<DiagText.PermissionFact> facts = new ArrayList<>();
        String me = context.getPackageName();
        addPermissionFacts(facts, "launcher " + me, me, Process.myUid());
        if (!playerPkg.equals(me)) {
            int uid = -1;
            try {
                uid = context.getPackageManager().getApplicationInfo(playerPkg, 0).uid;
            } catch (PackageManager.NameNotFoundException ignored) {
                // not installed: every line says unknown
            }
            addPermissionFacts(facts, "player " + playerPkg, playerPkg, uid);
        }
        facts.add(new DiagText.PermissionFact("launcher " + me, "DEVICE_OWNER",
                Utils.isDeviceOwner(context) ? DiagText.GRANTED : DiagText.DENIED));
        return DiagText.permissions(facts);
    }

    private void addPermissionFacts(List<DiagText.PermissionFact> out, String who, String pkg, int uid) {
        PackageManager pm = context.getPackageManager();
        AppOpsManager ops = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
        for (String name : WATCHED) {
            String state;
            if (name.equals("SYSTEM_ALERT_WINDOW")) {
                state = appOp(ops, "android:system_alert_window", uid, pkg);
            } else if (name.equals("PACKAGE_USAGE_STATS")) {
                state = appOp(ops, "android:get_usage_stats", uid, pkg);
            } else {
                state = uid < 0 ? DiagText.UNKNOWN
                        : pm.checkPermission("android.permission." + name, pkg) == PackageManager.PERMISSION_GRANTED
                        ? DiagText.GRANTED : DiagText.DENIED;
            }
            out.add(new DiagText.PermissionFact(who, name, state));
        }
    }

    private static String appOp(AppOpsManager ops, String op, int uid, String pkg) {
        if (ops == null || uid < 0) {
            return DiagText.UNKNOWN;
        }
        try {
            int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? ops.unsafeCheckOpNoThrow(op, uid, pkg)
                    : ops.checkOpNoThrow(op, uid, pkg);
            switch (mode) {
                case AppOpsManager.MODE_ALLOWED:
                    return DiagText.ALLOWED;
                case AppOpsManager.MODE_IGNORED:
                case AppOpsManager.MODE_ERRORED:
                    return DiagText.IGNORED;
                case AppOpsManager.MODE_DEFAULT:
                    return DiagText.DEFAULT;
                default:
                    return DiagText.UNKNOWN;
            }
        } catch (RuntimeException e) {
            return DiagText.UNKNOWN;
        }
    }

    // ---- logcat

    @Override
    public String logcatOwn(DiagPlan plan) throws Exception {
        List<String> cmd = baseLogcat(plan);
        if (holds(READ_LOGS)) {
            // with READ_LOGS plain logcat shows every app: keep this process only
            cmd.add("--pid=" + Process.myPid());
        }
        return runLogcat(cmd);
    }

    @Override
    public String logcatAll(DiagPlan plan) throws Exception {
        List<String> cmd = baseLogcat(plan);
        cmd.add("-b");
        cmd.add("all");
        return runLogcat(cmd);
    }

    private static List<String> baseLogcat(DiagPlan plan) {
        List<String> cmd = new ArrayList<>();
        cmd.add("logcat");
        cmd.add("-d");
        cmd.add("-v");
        cmd.add("threadtime");
        cmd.add("-t");
        cmd.add(plan.sinceMinutes > 0
                ? LogcatText.sinceArg(System.currentTimeMillis(), plan.sinceMinutes, TimeZone.getDefault())
                : Integer.toString(plan.logcatLines));
        return cmd;
    }

    private static String runLogcat(List<String> cmd) throws Exception {
        java.lang.Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        try {
            // a wedged logd keeps the pipe open: the watchdog destroys logcat at the timeout, the section reports it
            String text = ProcessGuard.readText(p, LOGCAT_READ_CAP, LOGCAT_TIMEOUT_S * 1000);
            if (!p.waitFor(2, TimeUnit.SECONDS)) {
                text += "[logcat did not exit after its output ended]\n";
            }
            return text;
        } catch (ProcessGuard.TimedOutException e) {
            throw new java.util.concurrent.TimeoutException("logcat " + e.getMessage());
        } finally {
            p.destroy();
        }
    }

    // ---- exit reasons

    @Override
    public String exitReasons() throws Exception {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw new UnsupportedOperationException("sdk " + Build.VERSION.SDK_INT);
        }
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        List<ApplicationExitInfo> infos = am.getHistoricalProcessExitReasons(playerPkg, 0, EXIT_RECORDS);
        List<ExitRecord> records = new ArrayList<>();
        int traceBudget = ExitReasonText.TRACES_TOTAL_CAP_BYTES;
        for (ApplicationExitInfo i : infos) {
            ExitRecord r = new ExitRecord();
            r.reason = i.getReason();
            r.status = i.getStatus();
            r.importance = i.getImportance();
            r.pssKb = i.getPss();
            r.rssKb = i.getRss();
            r.timestampMs = i.getTimestamp();
            r.pid = i.getPid();
            r.processName = i.getProcessName();
            r.description = i.getDescription();
            if (ExitReasonText.wantsTrace(r.reason) && traceBudget > 0) {
                try (InputStream t = i.getTraceInputStream()) {
                    if (t != null) {
                        r.trace = CappedReader.read(t, Math.min(traceBudget, ExitReasonText.TRACE_CAP_BYTES));
                        traceBudget -= r.trace.length();
                    }
                } catch (java.io.IOException ignored) {
                    // no trace for this record
                }
            }
            records.add(r);
        }
        return ExitReasonText.build(playerPkg, records);
    }
}
