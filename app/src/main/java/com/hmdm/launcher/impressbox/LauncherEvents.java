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
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.events.AppChanges;
import com.hmdm.launcher.impressbox.events.BootTracker;
import com.hmdm.launcher.impressbox.events.ConfigFingerprints;
import com.hmdm.launcher.impressbox.events.ConfigTrigger;
import com.hmdm.launcher.impressbox.events.PushRules;
import com.hmdm.launcher.impressbox.events.StructuredEvents;
import com.hmdm.launcher.json.PushMessage;
import com.hmdm.launcher.json.ServerConfig;
import com.hmdm.launcher.util.Utils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

/**
 * impressBox: Android glue of the structured events boot, configuration, application and push
 * (docs/launcher-events.md). The pure builders and decisions are in impressbox/events (StructuredEvents,
 * BootTracker, ConfigFingerprints, AppChanges, PushRules, ConfigTrigger); this class reads the facts from Android
 * and hands the finished {@link com.hmdm.launcher.impressbox.events.EventSpec} to {@link ElkLog#event}. Every
 * method catches its own errors: an event must never break the launcher. No secrets: setting names, never values;
 * a push's type and size, never its payload.
 */
public final class LauncherEvents {

    private static final String DIR = "impressbox/events";
    private static final String BOOT_MARKER = "boot.marker";
    private static final String CONFIG_HASHES = "config.hashes";
    private static final long REMOVAL_WAIT_MS = 60_000;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AppChanges.AttemptCounter ATTEMPTS = new AppChanges.AttemptCounter();
    private static final AppChanges.Attempts<PendingApp> PENDING = new AppChanges.Attempts<>();
    private static final Object BOOT_LOCK = new Object();
    private static final Object CONFIG_LOCK = new Object();
    private static final java.util.concurrent.ExecutorService IO = java.util.concurrent.Executors.newSingleThreadExecutor();

    private static volatile long lastConfigPushAt;
    private static boolean syncedSinceStart;
    private static int configFailuresInRow;

    private LauncherEvents() {
    }

    // ---- boot --------------------------------------------------------------------------------------------------

    /**
     * Queues launcher.boot once per device boot. Called at every launcher process start and after every configuration
     * sync: the event waits (marker file) until the device number is known. Blocking file I/O: call from a worker.
     */
    public static void boot(Context context) {
        try {
            synchronized (BOOT_LOCK) {
                Context app = appContext(context);
                String number = SettingsHelper.getInstance(app).getDeviceId();
                long count = Settings.Global.getInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
                BootTracker.Facts facts = new BootTracker.Facts(count, SystemClock.elapsedRealtime(),
                        System.currentTimeMillis(), BuildConfig.VERSION_NAME);
                File file = new File(dir(app), BOOT_MARKER);
                BootTracker.Result r = BootTracker.decide(BootTracker.Marker.parse(readFile(file)), facts,
                        Build.TIME, number != null && !number.isEmpty());
                writeFile(file, r.marker.serialize());
                if (r.emit) {
                    ElkLog.event(app, StructuredEvents.boot(count >= 0 ? count : null, com.hmdm.launcher.impressbox.command.BootInfo.bootReason(),
                            facts.elapsedMs, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME, r.previousVersion,
                            Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL,
                            Utils.isDeviceOwner(app), r.bootEpochMs, r.lastSeenTs));
                }
            }
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    // ---- configuration -----------------------------------------------------------------------------------------

    /** A configUpdated push arrived: the sync that follows is the push's. */
    public static void configPushSeen() {
        lastConfigPushAt = System.currentTimeMillis();
    }

    /**
     * A configuration sync finished (ConfigUpdater, TASK_SUCCESS). Compares one hash per top-level setting with the
     * last sync and sends the names that changed. Also gives a pending boot event its chance (number now known).
     */
    public static void configSucceeded(Context context, boolean userInteraction, long startedAtMs, ServerConfig config) {
        try {
            final Context app = appContext(context);
            long now = System.currentTimeMillis();
            final ServerConfig configNow = config;
            final boolean first;
            synchronized (CONFIG_LOCK) {
                first = !syncedSinceStart;
                syncedSinceStart = true;
                configFailuresInRow = 0;
            }
            final String trigger = ConfigTrigger.choose(userInteraction, lastConfigPushAt, now, first);
            final long duration = Math.max(0, now - startedAtMs);
            // the file work runs off the caller's thread (ConfigUpdater calls this on the UI thread)
            IO.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        // the tree conversion of a large config is slow on a weak CPU: here, not on the UI thread
                        Map<String, String> hashes = new TreeMap<>();
                        if (configNow != null) {
                            JsonNode tree = MAPPER.valueToTree(configNow);
                            for (Iterator<Map.Entry<String, JsonNode>> it = tree.fields(); it.hasNext(); ) {
                                Map.Entry<String, JsonNode> e = it.next();
                                hashes.put(e.getKey(), ConfigFingerprints.hash(e.getValue().toString()));
                            }
                        }
                        File file = new File(dir(app), CONFIG_HASHES);
                        Map<String, String> old = ConfigFingerprints.parse(readFile(file));
                        java.util.List<String> changedKeys = ConfigFingerprints.changedKeys(old, hashes);
                        boolean changed = old == null || !changedKeys.isEmpty();
                        writeFile(file, ConfigFingerprints.serialize(hashes));
                        ElkLog.event(app, StructuredEvents.configUpdated(trigger, changed, null, changedKeys, null,
                                null, duration, hashes.isEmpty() ? null : ConfigFingerprints.revision(hashes)));
                        boot(app);
                    } catch (RuntimeException ignored) {
                        // never break the worker
                    }
                }
            });
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    /** A configuration sync did not finish. stage: "http" (the server answered with an error) or "connect". */
    public static void configFailed(Context context, boolean userInteraction, String stage, String reason) {
        try {
            int failures;
            synchronized (CONFIG_LOCK) {
                failures = ++configFailuresInRow;
            }
            String trigger = ConfigTrigger.choose(userInteraction, lastConfigPushAt, System.currentTimeMillis(),
                    !syncedSinceStart);
            ElkLog.event(appContext(context), StructuredEvents.configFailed(trigger, stage, null, reason, failures));
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    // ---- applications ------------------------------------------------------------------------------------------

    private static final class PendingApp {
        final String previousVersion;
        final String targetVersion;
        final long startedAtMs;
        final Long previousUpdateTime;

        PendingApp(String previousVersion, String targetVersion, long startedAtMs, Long previousUpdateTime) {
            this.previousUpdateTime = previousUpdateTime;
            this.previousVersion = previousVersion;
            this.targetVersion = targetVersion;
            this.startedAtMs = startedAtMs;
        }
    }

    /** An install or update is about to start: remember the version on the device now and the time. */
    public static void appInstallBegin(Context context, String pkg, String targetVersion) {
        try {
            Installed now = installed(appContext(context), pkg);
            PENDING.begin(pkg, new PendingApp(now == null ? null : now.version, targetVersion,
                    System.currentTimeMillis(), now == null ? null : now.updatedAtMs));
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    /**
     * The installer session of pkg is gone and its completion was never heard: report the attempt once, by
     * whether the package was written since it began.
     */
    public static void appInstallUnheard(Context context, String pkg, String trigger) {
        try {
            Context app = appContext(context);
            PendingApp p = PENDING.take(pkg);
            if (p == null) {
                return; // reported already
            }
            Installed now = installed(app, pkg);
            if (AppChanges.changed(p.previousUpdateTime, now == null ? null : now.updatedAtMs)) {
                reportSucceeded(app, pkg, p, now, trigger);
            } else {
                reportFailed(app, pkg, p, now, "install", "completion not received", trigger);
            }
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    /** The installer reported success for pkg: installed or updated, with the version now on the device. */
    public static void appInstallSucceeded(Context context, String pkg, String trigger) {
        try {
            Context app = appContext(context);
            AppChanges.Claim<PendingApp> claim = PENDING.claim(pkg);
            if (claim == null) {
                return; // reported already
            }
            Installed now = installed(app, pkg);
            if (now == null) {
                return;
            }
            reportSucceeded(app, pkg, claim.attempt, now, trigger);
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    private static void reportSucceeded(Context app, String pkg, PendingApp p, Installed now, String trigger) {
        ATTEMPTS.reset(pkg);
        Long duration = p == null ? null : System.currentTimeMillis() - p.startedAtMs;
        String previous = p == null ? null : p.previousVersion;
        if (AppChanges.INSTALLED.equals(AppChanges.classify(previous))) {
            ElkLog.event(app, StructuredEvents.appInstalled(pkg, now.version, now.code, trigger, null, duration));
        } else {
            ElkLog.event(app, StructuredEvents.appUpdated(pkg, now.version, now.code, previous, trigger, null,
                    duration));
        }
    }

    /** One failed install attempt (installer status, session error). stage: install (or download, verify). */
    public static void appInstallFailed(Context context, String pkg, String stage, String reason, String trigger) {
        try {
            Context app = appContext(context);
            AppChanges.Claim<PendingApp> claim = PENDING.claim(pkg);
            if (claim == null) {
                return; // reported already
            }
            reportFailed(app, pkg, claim.attempt, installed(app, pkg), stage, reason, trigger);
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    private static void reportFailed(Context app, String pkg, PendingApp p, Installed now, String stage,
                                     String reason, String trigger) {
        String installedVersion = now == null ? null : now.version;
        String previous = p != null ? p.previousVersion : installedVersion;
        String target = p == null ? null : p.targetVersion;
        ElkLog.event(app, StructuredEvents.appFailed(pkg, AppChanges.operation(previous), stage, target,
                installedVersion, reason, null, ATTEMPTS.next(pkg, target), trigger, null));
    }

    /** The download of an application failed before any install began. */
    public static void appDownloadFailed(Context context, String pkg, String targetVersion, String reason,
                                         String trigger) {
        try {
            Context app = appContext(context);
            Installed now = installed(app, pkg);
            String installedVersion = now == null ? null : now.version;
            ElkLog.event(app, StructuredEvents.appFailed(pkg, AppChanges.operation(installedVersion), "download",
                    targetVersion, installedVersion, reason, null, ATTEMPTS.next(pkg, targetVersion), trigger, null));
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    /**
     * An uninstall was just requested. The installer's answer for an uninstall carries no package name, so the
     * result is read from the package list: gone within a minute = removed, else failed (stage uninstall).
     */
    public static void appRemoveWatch(final Context context, final String pkg, final String trigger) {
        try {
            final Context app = appContext(context);
            final Installed before = installed(app, pkg);
            if (before == null) {
                return; // nothing to remove
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    long end = System.currentTimeMillis() + REMOVAL_WAIT_MS;
                    while (System.currentTimeMillis() < end) {
                        if (installed(app, pkg) == null) {
                            ElkLog.event(app, StructuredEvents.appRemoved(pkg, before.version, before.code, trigger,
                                    null));
                            return;
                        }
                        try {
                            Thread.sleep(2_000);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    Installed still = installed(app, pkg);
                    ElkLog.event(app, StructuredEvents.appFailed(pkg, "remove", "uninstall", null,
                            still == null ? null : still.version, "still installed after 60 s", null,
                            ATTEMPTS.next(pkg, "remove"), trigger, null));
                }
            }, "impressbox-app-remove");
            t.setDaemon(true);
            t.start();
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    private static final class Installed {
        final String version;
        final long code;
        final long updatedAtMs;

        Installed(String version, long code, long updatedAtMs) {
            this.updatedAtMs = updatedAtMs;
            this.version = version;
            this.code = code;
        }
    }

    private static Installed installed(Context context, String pkg) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(pkg, 0);
            long code = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? info.getLongVersionCode() : info.versionCode;
            return new Installed(info.versionName, code, info.lastUpdateTime);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---- push --------------------------------------------------------------------------------------------------

    /**
     * Every push message, before it is handled. The type and the size of the payload only; for impressbox.cmd the
     * command id as far as the unverified text shows it, never the envelope. The verified command's own events
     * (launcher.cmd.*) follow from the command package.
     */
    public static void pushReceived(Context context, PushMessage message) {
        try {
            if (message == null) {
                return;
            }
            String type = message.getMessageType();
            String payload = message.getPayload();
            String cmdId = "impressbox.cmd".equals(type) ? PushRules.commandId(payload) : null;
            ElkLog.event(appContext(context), StructuredEvents.pushReceived(type,
                    payload == null ? 0 : payload.getBytes(StandardCharsets.UTF_8).length, null,
                    PushRules.handled(type, BuildConfig.ALLOW_PUSH_RUN_COMMAND), cmdId));
        } catch (RuntimeException ignored) {
            // never break the caller
        }
    }

    // ---- files -------------------------------------------------------------------------------------------------

    private static Context appContext(Context context) {
        Context a = context.getApplicationContext();
        return a != null ? a : context;
    }

    private static File dir(Context app) {
        File d = new File(app.getFilesDir(), DIR);
        if (!d.isDirectory()) {
            d.mkdirs();
        }
        return d;
    }

    private static String readFile(File f) {
        if (!f.isFile()) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0 && out.size() < 262_144) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeFile(File f, String text) {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            return;
        }
        if (!tmp.renameTo(f)) {
            tmp.delete();
        }
    }
}
