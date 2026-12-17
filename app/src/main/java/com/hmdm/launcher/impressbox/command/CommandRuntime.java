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

package com.hmdm.launcher.impressbox.command;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;

import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.impressbox.adb.AdbSessionService;
import com.hmdm.launcher.impressbox.command.player.HideRestart;
import com.hmdm.launcher.impressbox.command.player.PlayerCommands;
import com.hmdm.launcher.impressbox.shell.ShellCommands;
import com.hmdm.launcher.util.RemoteLogger;

import java.io.File;

/**
 * The parts of the command path that live as long as the process: server clock, verifier, executor, the disk state
 * (seen ids, limits, pending results) under files/impressbox/command/. Handlers of the commands are registered in
 * {@link #pushHandlers}: until P3.3 and later add them, every command answers UNSUPPORTED.
 */
public final class CommandRuntime {

    /** Server time for the verifier; fed by {@link ServerDateInterceptor}. */
    public static final ServerClock CLOCK = new ServerClock(SystemClock::elapsedRealtime, System::currentTimeMillis);

    private static CommandRuntime instance;

    final CommandVerifier verifier;
    final CommandExecutor executor;
    final EventSink sink;
    final RefusalReportLimiter refusalLimiter = new RefusalReportLimiter();
    /** The handlers of the commands. A later task registers its command here. */
    public final HandlerRegistry pushHandlers = new HandlerRegistry();

    private CommandRuntime(Context context) {
        File dir = new File(context.getFilesDir(), "impressbox/command");
        BuildKind kind = BuildKind.fromConfig(BuildConfig.COMMAND_BUILD_KIND);
        CommandKeyRing keys;
        try {
            keys = CommandKeyRing.fromConfig(BuildConfig.COMMAND_PUBLIC_KEYS, kind);
        } catch (IllegalArgumentException e) {
            // a malformed key list is a build error: no key, so no command is accepted
            keys = CommandKeyRing.fromConfig("", kind);
        }
        sink = CommandEventSink.create(context);
        attachClock(context);
        // the serial binding is required on every build except a lab build (see docs/launcher-remote-commands.md, step 4)
        verifier = new CommandVerifier(keys, CLOCK,
                new FileSeenIdStore(replayStateFiles(context, "seen-ids.txt"), InMemorySeenIdStore.DEFAULT_CAPACITY,
                        line -> RemoteLogger.log(context, Const.LOG_WARN, line), isEnrolled(context)),
                new AndroidDeviceSerial(), kind != BuildKind.LAB,
                line -> RemoteLogger.log(context, Const.LOG_INFO, line));
        PendingStore pending = sharedPending(context);
        executor = new CommandExecutor(new AndroidDeviceEnv(context), CLOCK,
                new LimitTracker(new File(dir, "limits.txt")), pending, sink);
        // a pending result that nobody finishes is resolved FAILED at its deadline
        final java.util.concurrent.ScheduledThreadPoolExecutor timer = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "impressbox-pending-deadline");
            t.setDaemon(true);
            return t;
        });
        final Context appContext = context;
        executor.setDeadlineTimer((delay, task) -> timer.schedule(task, delay, java.util.concurrent.TimeUnit.SECONDS),
                () -> BootInfo.now(appContext));
        // each family registers on its own: one that fails to register leaves the others (and the network guard's
        // recovery at start) working; the missing commands answer UNSUPPORTED
        final PendingStore pendingStore = pending;
        final EventSink eventSink = sink;
        // P3.3: reboot, startPlayer, restartPlayer
        registerSafely(context, "player", () -> PlayerCommands.register(context, pushHandlers, pendingStore, eventSink));
        // P4.1: setSetting (settings allow-list)
        registerSafely(context, "settings", () -> com.hmdm.launcher.impressbox.settings.SettingsCommands.register(context, pushHandlers));
        // P3.7: exec, getCapabilities, and the L2 force-stop of restartPlayer
        registerSafely(context, "shell", () -> ShellCommands.register(context, pushHandlers));
        // P3.6: collectDiag
        registerSafely(context, "diag", () -> com.hmdm.launcher.impressbox.command.diag.DiagCommands.register(context, pushHandlers));
        // P4.2b: wifiAdd, setProxy, setPrivateDns inside the network guard (each only where this Android level offers it)
        registerSafely(context, "netguard", () -> com.hmdm.launcher.impressbox.netguard.NetGuardCommands.register(context, pushHandlers, pendingStore, eventSink));
        // P3.4: adbSession (only where the ADB keeper runs, otherwise it stays UNSUPPORTED)
        if (BuildConfig.KEEP_ADB_ENABLED) {
            registerSafely(context, "adbSession", () -> AdbSessionService.register(context, pushHandlers));
        }
    }

    private static PendingStore sharedPending;

    /** The one pending store of the process: the runtime and the network guard's recovery must see the same records. */
    static synchronized PendingStore sharedPending(Context context) {
        if (sharedPending == null) {
            sharedPending = new PendingStore(new File(context.getApplicationContext().getFilesDir(),
                    "impressbox/command/pending.json"));
        }
        return sharedPending;
    }

    private static void registerSafely(Context context, String family, Runnable registration) {
        try {
            registration.run();
        } catch (Throwable e) {
            RemoteLogger.log(context, Const.LOG_WARN, "IBCMD registering " + family + " commands failed: " + e);
        }
    }

    /**
     * Connects the server clock to its state file, so the highest server time seen survives a restart and a reboot.
     * Called as the app starts, before the first HMDM answer; calling it again does nothing.
     */
    public static void attachClock(Context context) {
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        CLOCK.attach(replayStateFiles(app, "server-clock.txt"),
                line -> RemoteLogger.log(app, Const.LOG_WARN, line), isEnrolled(app));
    }

    /**
     * The two copies of a replay state file: the app's files directory (as before) and the device-protected storage,
     * a second location in the app's own data that the HMDM remote-file list cannot reach (see RemoteFilePaths).
     * Without device-protected storage the second copy goes to the no-backup directory.
     */
    static java.util.List<File> replayStateFiles(Context context, String name) {
        java.util.List<File> files = new java.util.ArrayList<>();
        files.add(new File(context.getFilesDir(), "impressbox/command/" + name));
        File second = null;
        try {
            second = context.createDeviceProtectedStorageContext().getFilesDir();
        } catch (RuntimeException e) {
            // falls back below
        }
        if (second == null || second.equals(context.getFilesDir())) {
            second = context.getNoBackupFilesDir();
        }
        if (second != null) {
            files.add(new File(second, "impressbox/command/" + name));
        }
        return files;
    }

    private static boolean isEnrolled(Context context) {
        try {
            String id = com.hmdm.launcher.helper.SettingsHelper.getInstance(context).getDeviceId();
            return id != null && !id.isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static synchronized CommandRuntime get(Context context) {
        if (instance == null) {
            instance = new CommandRuntime(context.getApplicationContext());
        }
        return instance;
    }

    public CommandExecutor executor() {
        return executor;
    }

    /**
     * Sends the results that came due while the launcher was away (a reboot, a restart). Called on a worker thread;
     * it does not wait for the network guard recovery (which may wait for Wi-Fi or the ADB keeper), because
     * {@link PendingStore#setHold} keeps the generic resolver away from the commands the guard still owns.
     */
    public static void resolvePending(final Context context) {
        final CommandRuntime[] rt = new CommandRuntime[1];
        StartupSequence.run(new StartupSequence.Steps() {
            @Override
            public void unhideHiddenPlayer() {
                // a restartPlayer HIDE cut off between the hide and the unhide: unhide the player first, whatever else fails
                PlayerCommands.recoverHiddenPlayer(context, HideRestart.UNHIDE_ATTEMPTS);
            }

            @Override
            public void buildNetworkGuard() {
                // the guard and its recovery need only the context, the pending store and an event sink, not the whole runtime
                com.hmdm.launcher.impressbox.netguard.NetGuardCommands.ensure(context, sharedPending(context),
                        CommandEventSink.create(context.getApplicationContext()));
            }

            @Override
            public void buildRuntime() {
                rt[0] = get(context);
            }

            @Override
            public void startNetworkGuardRecovery() {
                // P4.2b: a network change cut off by a crash or reboot is restored and its result sent in the background; it
                // runs even when the runtime failed to start: the restore matters more than the command path.
                com.hmdm.launcher.impressbox.netguard.NetGuardCommands.recoverAtStart();
            }

            @Override
            public void resolveGeneric() {
                if (rt[0] != null) {
                    rt[0].executor.resolvePending(BootInfo.now(context));
                }
            }
        }, line -> RemoteLogger.log(context, Const.LOG_WARN, line));
    }
}
