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
        verifier = new CommandVerifier(keys, CLOCK, new FileSeenIdStore(new File(dir, "seen-ids.txt")));
        PendingStore pending = new PendingStore(new File(dir, "pending.json"));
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

    private static void registerSafely(Context context, String family, Runnable registration) {
        try {
            registration.run();
        } catch (Throwable e) {
            RemoteLogger.log(context, Const.LOG_WARN, "IBCMD registering " + family + " commands failed: " + e);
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

    /** Sends the results that came due while the launcher was away (a reboot, a restart). Blocking: a worker thread. */
    public static void resolvePending(Context context) {
        CommandRuntime rt = null;
        try {
            rt = get(context);
        } catch (Throwable e) {
            RemoteLogger.log(context, Const.LOG_WARN, "IBCMD runtime failed to start: " + e);
        }
        // P4.2b: a network change cut off by a crash or reboot is restored first and its result sent, so the
        // generic resolver below does not report that command as lost. It runs even when the runtime above failed:
        // the restore matters more than the command path.
        try {
            com.hmdm.launcher.impressbox.netguard.NetGuardCommands.recoverAtStart();
        } catch (Throwable e) {
            RemoteLogger.log(context, Const.LOG_WARN, "IBCMD network guard recovery failed: " + e);
        }
        if (rt == null) {
            return;
        }
        try {
            rt.executor.resolvePending(BootInfo.now(context));
        } catch (Throwable e) {
            RemoteLogger.log(context, Const.LOG_WARN, "IBCMD pending resolve failed: " + e);
        }
    }
}
