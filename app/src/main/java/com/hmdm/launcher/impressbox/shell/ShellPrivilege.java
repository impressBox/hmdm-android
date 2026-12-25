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
package com.hmdm.launcher.impressbox.shell;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.impressbox.ServerSettings;
import com.hmdm.launcher.impressbox.adb.OnOffSetting;
import com.hmdm.launcher.impressbox.command.player.ForceStopper;
import com.hmdm.launcher.util.RemoteLogger;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The launcher's shell level (L2/L3) on this device: its own ADB key, the local ADB client, and what the level is used
 * for inside the launcher (force-stop of the player, self-grant of development permissions). One per process.
 *
 * Nothing here runs by itself unless the launcher setting {@code local_shell_auto} is on ({@link #byItself}); a command
 * from the server may still use the shell.
 *
 * Self-grant (only with {@code local_shell_auto}): when the local adbd accepts the launcher, it runs {@code pm grant} for DUMP and READ_LOGS on itself (what
 * the Writer does at provisioning on new devices) and writes a log line for each. READ_LOGS carries a group id, so
 * Android may restart the launcher process once when it is granted; the line is written before the grant and the grant
 * is skipped next time because the permission is held.
 */
public final class ShellPrivilege implements ForceStopper {

    // an earlier build wrote the private key to this file; the key now lives in AndroidKeyStore and the file is removed
    private static final String LEGACY_KEY_FILE = "impressbox/adb/adbkey";
    private static final String GRANT_FILE = "impressbox/adb/grant-attempt";
    private static final String[] SELF_GRANT = {Manifest.permission.DUMP, Manifest.permission.READ_LOGS};
    
    private static ShellPrivilege instance;

    private final Context context;
    private final AdbKeyHolder keys;
    private final AdbShell shell;
    private final GrantRetry grantRetry;

    private ShellPrivilege(Context context) {
        this.context = context;
        String name = "impressbox-launcher@" + context.getPackageName();
        File legacy = new File(context.getFilesDir(), LEGACY_KEY_FILE);
        if (legacy.exists()) {
            legacy.delete();
        }
        new File(legacy.getPath() + ".tmp").delete();
        this.keys = new AdbKeyHolder(new AndroidKeyStoreBackend(), name, System::currentTimeMillis);
        this.grantRetry = new GrantRetry(new GrantRetry.FileStore(new File(context.getFilesDir(), GRANT_FILE)),
                GrantRetry.RETRY_MS);
        final android.content.ContentResolver resolver = context.getContentResolver();
        this.shell = new AdbShell("127.0.0.1", () -> ShellRules.ports(systemProperty("service.adb.tcp.port")),
                keys::privateKey, System::currentTimeMillis,
                key -> android.provider.Settings.Global.getString(resolver, key));
    }

    public static synchronized ShellPrivilege get(Context context) {
        if (instance == null) {
            instance = new ShellPrivilege(context.getApplicationContext());
        }
        return instance;
    }

    public AdbShell shell() {
        return shell;
    }

    /**
     * The check of the local ADB (kept for a while). When it shows the shell level and {@code local_shell_auto} is on,
     * the self-grant runs once (and again after 10 minutes while a permission is still missing). Blocking: worker thread
     * only. Code that runs by itself asks through {@link #byItself}.
     */
    public AdbShell.Probe probe() {
        AdbShell.Probe p = shell.probe();
        if (p.status == AdbShell.Status.OK) {
            byItself(() -> {
                selfGrant();
                return null;
            });
        }
        return p;
    }

    /** Runs {@code check} only when {@code local_shell_auto} is on, else null: {@link ShellRules#byItself}. */
    public <T> T byItself(Supplier<T> check) {
        String setting = null;
        try {
            setting = ServerSettings.get(context, OnOffSetting.LOCAL_SHELL_AUTO);
        } catch (RuntimeException e) {
            // unreadable settings: off
        }
        return ShellRules.byItself(setting, check);
    }

    /** The level reached by the local ADB right now. */
    public AdbShell.Level level() {
        return probe().level;
    }

    /** The public key as a line of an adb_keys file, or null when no key could be made. Creates the key on first use. */
    public String publicKeyLine() {
        try {
            return keys.publicKeyLine();
        } catch (Exception e) {
            return null;
        }
    }

    /** The development permissions the launcher holds, among those the shell level can grant. */
    public List<String> heldPermissions() {
        List<String> held = new ArrayList<>();
        for (String perm : new String[]{Manifest.permission.READ_LOGS, Manifest.permission.DUMP,
                Manifest.permission.WRITE_SECURE_SETTINGS, "android.permission.PACKAGE_USAGE_STATS"}) {
            if (granted(perm)) {
                held.add(perm.substring("android.permission.".length()));
            }
        }
        return held;
    }

    private boolean granted(String perm) {
        try {
            if ("android.permission.PACKAGE_USAGE_STATS".equals(perm)) {
                android.app.AppOpsManager ops = (android.app.AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
                return ops != null && ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                        android.os.Process.myUid(), context.getPackageName()) == android.app.AppOpsManager.MODE_ALLOWED;
            }
            return context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private synchronized void selfGrant() {
        List<String> missing = new ArrayList<>();
        for (String perm : SELF_GRANT) {
            if (!granted(perm)) {
                missing.add(perm);
            }
        }
        // the time is stored before the grant: a grant that restarts the process does not start again at once
        if (missing.isEmpty() || !grantRetry.begin(System.currentTimeMillis())) {
            return;
        }
        for (String perm : missing) {
            String short1 = perm.substring("android.permission.".length());
            try {
                // before the grant: READ_LOGS may restart this process
                RemoteLogger.log(context, Const.LOG_INFO, "IBADB self-grant " + short1 + " through the local adbd");
                ShellResult r = shell.run("pm grant " + context.getPackageName() + " " + perm, 10_000, 2048);
                boolean ok = Integer.valueOf(0).equals(r.exitCode) && granted(perm);
                RemoteLogger.log(context, ok ? Const.LOG_INFO : Const.LOG_WARN, "IBADB self-grant " + short1
                        + (ok ? " done" : " failed: exit " + r.exitCode + " " + ShellRules.head(r.text().trim(), 200)));
            } catch (AdbException e) {
                RemoteLogger.log(context, Const.LOG_WARN, "IBADB self-grant " + short1 + " failed: " + e.kind + " " + e.getMessage());
                return;
            }
        }
    }

    // ---- ForceStopper (P3.3 restartPlayer method forceStop)

    @Override
    public boolean available() {
        return shell.probe().status == AdbShell.Status.OK;
    }

    @Override
    public boolean forceStop(String pkg) throws Exception {
        if (!ShellRules.safePackage(pkg)) {
            throw new IllegalArgumentException("not a package name");
        }
        ShellResult r = shell.run("am force-stop " + pkg, 15_000, 2048);
        RemoteLogger.log(context, Const.LOG_INFO, "IBADB am force-stop " + pkg + " exit " + r.exitCode);
        return Integer.valueOf(0).equals(r.exitCode);
    }

    public static String systemProperty(String name) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Method m = c.getMethod("get", String.class, String.class);
            return (String) m.invoke(null, name, "");
        } catch (Throwable e) {
            // hidden API blocked: ask getprop
        }
        try {
            Process p = new ProcessBuilder("getprop", name).redirectErrorStream(true).start();
            try {
                return com.hmdm.launcher.impressbox.command.ProcessGuard.guard(p, 5_000, proc -> {
                    try (java.io.BufferedReader r = new java.io.BufferedReader(
                            new java.io.InputStreamReader(proc.getInputStream(), "UTF-8"))) {
                        String line = r.readLine();
                        return line == null ? null : line.trim();
                    }
                });
            } finally {
                p.destroy();
            }
        } catch (Throwable e) {
            return null;
        }
    }
}
