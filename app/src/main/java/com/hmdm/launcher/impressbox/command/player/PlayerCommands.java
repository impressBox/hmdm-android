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

package com.hmdm.launcher.impressbox.command.player;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandEvents;
import com.hmdm.launcher.impressbox.command.CommandHandler;
import com.hmdm.launcher.impressbox.command.CommandOutcome;
import com.hmdm.launcher.impressbox.command.CommandRequest;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.command.CommandRuntime;
import com.hmdm.launcher.impressbox.command.EventSink;
import com.hmdm.launcher.impressbox.command.HandlerRegistry;
import com.hmdm.launcher.impressbox.command.BootInfo;
import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.PendingStore;
import com.hmdm.launcher.json.ServerConfig;
import com.hmdm.launcher.pro.KioskController;
import com.hmdm.launcher.pro.ProUtils;
import com.hmdm.launcher.util.LegacyUtils;
import com.hmdm.launcher.util.RemoteLogger;
import com.hmdm.launcher.util.Utils;
import com.hmdm.launcher.Const;

/**
 * Android side of {@code reboot}, {@code startPlayer} and {@code restartPlayer} (docs/launcher-remote-commands.md).
 * The decisions are in the pure classes of this package; this class only reads the device, acts and waits.
 * The handlers block (up to waitSeconds) and run on the push worker thread.
 */
public final class PlayerCommands {

    private static final long REBOOT_DEADLINE_SECONDS = 300;
    private static final long REBOOT_DELAY_MS = 2000;
    private static final long POLL_MS = 1000;
    private static final long SAMPLE_EVERY_MS = 10_000;
    private static final int DEFAULT_WAIT_SECONDS = 60;

    private static volatile ForceStopper forceStopper;

    private final Context context;
    private final PendingStore pending;
    private final EventSink sink;
    private final PlaybackTracker playback = new PlaybackTracker();
    private final PlayerStartLog startLog = new PlayerStartLog();

    private PlayerCommands(Context context, PendingStore pending, EventSink sink) {
        this.context = context;
        this.pending = pending;
        this.sink = sink;
    }

    /** P3.7 sets the L2 stopper here. */
    public static void setForceStopper(ForceStopper s) {
        forceStopper = s;
    }

    public static void register(Context context, HandlerRegistry registry, PendingStore pending, EventSink sink) {
        PlayerCommands c = new PlayerCommands(context.getApplicationContext(), pending, sink);
        registry.register("reboot", c::reboot);
        registry.register("startPlayer", c::startPlayer);
        registry.register("restartPlayer", c::restartPlayer);
        c.startSampler();
    }

    // ---- playback sampler (feeds the 2-minute reboot rule)

    private void startSampler() {
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    String pkg = playerPackage();
                    PlayerProbe probe = new PlayerProbe(context, pkg);
                    playback.sample(SystemClock.elapsedRealtime(), playing(probe));
                    Thread.sleep(SAMPLE_EVERY_MS);
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    // keep sampling
                    try {
                        Thread.sleep(SAMPLE_EVERY_MS);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
            }
        }, "impressbox-player-watch");
        t.setDaemon(true);
        t.start();
    }

    // ---- reboot

    private CommandOutcome reboot(CommandRequest r) {
        boolean rebootPending = false;
        for (PendingStore.Record rec : pending.all()) {
            if (PendingStore.AWAIT_REBOOT.equals(rec.awaiting)) {
                rebootPending = true;
            }
        }
        // sample now so a player that is up at this moment counts
        PlayerProbe probe = new PlayerProbe(context, playerPackage());
        playback.sample(SystemClock.elapsedRealtime(), playing(probe));
        RebootGate.Verdict v = RebootGate.check(playback.running(), playback.playbackMs(SystemClock.elapsedRealtime()),
                rebootPending);
        if (!v.go()) {
            CommandCode code = v.kind == RebootGate.Kind.REFUSED ? CommandCode.REFUSED : CommandCode.FAILED;
            return CommandOutcome.done(CommandResult.of(code, v.message));
        }
        BootSnapshot marker = BootInfo.now(context);
        String reason = r.args == null ? "" : r.args.path("reason").asText("");
        RemoteLogger.log(context, Const.LOG_INFO, "IBCMD reboot by " + r.actor + " reason=" + reason);
        // the executor writes the pending record after this method returns, so the reboot comes a little later
        new Thread(() -> {
            try {
                Thread.sleep(REBOOT_DELAY_MS);
                DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
                ComponentName admin = LegacyUtils.getAdminComponentName(context);
                dpm.reboot(admin);
            } catch (Exception e) {
                // no reboot: say so now instead of leaving the record to expire
                pending.remove(r.id);
                CommandResult failed = CommandResult.of(e instanceof SecurityException ? CommandCode.REFUSED
                        : CommandCode.FAILED, "the reboot call failed: " + e.getMessage());
                sink.emit(EventSink.WARN, CommandEvents.result(r.id, r.cmd, r.actor, null, failed));
            }
        }, "impressbox-reboot").start();
        // the marker is written by the executor before the reboot call (2 s delay), so it also works without BOOT_COUNT
        return CommandOutcome.awaitingReboot(marker, CommandRuntime.CLOCK.nowSeconds() + REBOOT_DEADLINE_SECONDS);
    }

    /** Running = health port answers and the player is not known to be behind another app. */
    private static boolean playing(PlayerProbe probe) {
        return probe.healthy() && !Boolean.FALSE.equals(probe.foreground());
    }

    // ---- startPlayer

    private CommandOutcome startPlayer(CommandRequest r) throws Exception {
        long t0 = SystemClock.elapsedRealtime();
        int wait = waitSeconds(r.args);
        String pkg = playerPackage();
        PlayerProbe probe = new PlayerProbe(context, pkg);
        PlayerState state = readState(pkg, probe);
        StartPlan plan = StartPlan.of(state);
        ObjectNode data = CommandResult.newData();
        data.put("package", pkg);
        switch (plan.action) {
            case FAIL_NOT_INSTALLED:
                data.put("installed", false);
                return fail("the player package " + pkg + " is not installed", data);
            case FAIL_DISABLED:
                data.put("installed", true);
                data.put("enabled", false);
                return fail("the player package " + pkg + " is disabled", data);
            case ALREADY_RUNNING:
                data.put("alreadyRunning", true);
                data.put("healthy", true);
                data.put("foreground", pkg);
                data.put("tookMs", SystemClock.elapsedRealtime() - t0);
                return CommandOutcome.done(new CommandResult(CommandCode.OK, "the player is already running", data));
            default:
                break;
        }
        data.put("alreadyRunning", false);
        if (plan.unhideFirst) {
            setHidden(pkg, false);
        }
        launch(pkg);
        startLog.started(CommandRuntime.CLOCK.nowSeconds());
        PlayerConfirmation conf = new PlayerConfirmation(false, PlayerConfirmation.PID_UNKNOWN, t0, wait * 1000L);
        return finishWait(conf, probe, pkg, data, t0, "the player started", "the player did not come up within " + wait + " s");
    }

    // ---- restartPlayer

    private CommandOutcome restartPlayer(CommandRequest r) throws Exception {
        long t0 = SystemClock.elapsedRealtime();
        int wait = waitSeconds(r.args);
        RestartMethod requested = RestartMethod.parse(r.args == null ? null : r.args.path("method").asText(null));
        ForceStopper fs = forceStopper;
        RestartMethodChooser.Choice choice = RestartMethodChooser.choose(requested, fs != null && fs.available());
        if (choice.method == null) {
            return CommandOutcome.done(CommandResult.of(choice.needsPrivilege ? CommandCode.NEEDS_PRIVILEGE
                    : CommandCode.BAD_ARGUMENT, choice.message));
        }
        long now = CommandRuntime.CLOCK.nowSeconds();
        long retry = startLog.restartWaitSeconds(now);
        if (retry > 0) {
            ObjectNode d = CommandResult.newData();
            d.put("retryAfterSeconds", retry);
            return CommandOutcome.done(new CommandResult(CommandCode.RATE_LIMITED,
                    "the player was started " + (PlayerStartLog.MIN_RESTART_INTERVAL_SECONDS - retry)
                            + " s ago, retry in " + retry + " s", d));
        }
        String pkg = playerPackage();
        PlayerProbe probe = new PlayerProbe(context, pkg);
        PlayerState state = readState(pkg, probe);
        ObjectNode data = CommandResult.newData();
        data.put("package", pkg);
        data.put("method", choice.method.wire);
        if (!state.installed && !state.hidden) {
            data.put("installed", false);
            return fail("the player package " + pkg + " is not installed", data);
        }
        int pidBefore = probe.pid();
        if (pidBefore > 0) {
            data.put("pidBefore", pidBefore);
        }
        switch (choice.method) {
            case FORCE_STOP:
                if (!forceStopper.forceStop(pkg)) {
                    return fail("force-stop did not run", data);
                }
                break;
            case HIDE:
                // killing by hiding ends the player process and its lock task; the launch below restores the kiosk
                setHidden(pkg, true);
                Thread.sleep(1500);
                setHidden(pkg, false);
                break;
            default:
                // KILL_BACKGROUND: bring the launcher to the front so the player is in the background, then kill it
                Intent home = new Intent(context, com.hmdm.launcher.ui.MainActivity.class);
                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                context.startActivity(home);
                Thread.sleep(1500);
                ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                am.killBackgroundProcesses(pkg);
                Thread.sleep(500);
                break;
        }
        launch(pkg);
        startLog.started(CommandRuntime.CLOCK.nowSeconds());
        PlayerConfirmation conf = new PlayerConfirmation(true, pidBefore, t0, wait * 1000L);
        return finishWait(conf, probe, pkg, data, t0, "the player restarted by " + choice.method.wire,
                "no new healthy player process within " + wait + " s");
    }

    // ---- shared

    private CommandOutcome finishWait(PlayerConfirmation conf, PlayerProbe probe, String pkg, ObjectNode data,
                                      long t0, String okMessage, String timeoutMessage) throws InterruptedException {
        boolean healthy = false;
        Boolean fg = null;
        while (true) {
            healthy = probe.healthy();
            fg = probe.foreground();
            PlayerConfirmation.State st = conf.sample(SystemClock.elapsedRealtime(), healthy, Boolean.TRUE.equals(fg),
                    probe.pid());
            if (st != PlayerConfirmation.State.WAITING) {
                data.put("healthy", healthy);
                if (fg != null) {
                    data.put("foreground", fg ? pkg : "other");
                }
                int pidAfter = conf.pidAfter();
                if (pidAfter > 0) {
                    data.put("pidAfter", pidAfter);
                }
                data.put("tookMs", SystemClock.elapsedRealtime() - t0);
                if (st == PlayerConfirmation.State.CONFIRMED) {
                    data.put("signal", conf.signal());
                    return CommandOutcome.done(new CommandResult(CommandCode.OK, okMessage + ", confirmed by "
                            + conf.signal(), data));
                }
                return CommandOutcome.done(new CommandResult(CommandCode.FAILED, timeoutMessage, data));
            }
            Thread.sleep(POLL_MS);
        }
    }

    private static CommandOutcome fail(String message, ObjectNode data) {
        return CommandOutcome.done(new CommandResult(CommandCode.FAILED, message, data));
    }

    private static int waitSeconds(JsonNode args) {
        return args == null ? DEFAULT_WAIT_SECONDS : args.path("waitSeconds").asInt(DEFAULT_WAIT_SECONDS);
    }

    private String playerPackage() {
        ServerConfig config = SettingsHelper.getInstance(context).getConfig();
        return PlayerResolver.resolve(config == null ? null : config.getMainApp(), context.getPackageName());
    }

    private PlayerState readState(String pkg, PlayerProbe probe) {
        DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        boolean hidden = false;
        try {
            hidden = dpm.isApplicationHidden(LegacyUtils.getAdminComponentName(context), pkg);
        } catch (RuntimeException e) {
            // not readable: treat as not hidden
        }
        boolean installed = false;
        boolean enabled = false;
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(pkg, 0);
            installed = true;
            enabled = info.enabled;
        } catch (PackageManager.NameNotFoundException e) {
            // stays false
        }
        if (hidden) {
            enabled = true; // a hidden package cannot be judged until it is unhidden
        }
        Boolean fg = probe.foreground();
        return new PlayerState(installed, enabled, hidden, probe.healthy(), Boolean.TRUE.equals(fg));
    }

    private void setHidden(String pkg, boolean hidden) {
        DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (!dpm.setApplicationHidden(LegacyUtils.getAdminComponentName(context), pkg, hidden)) {
            throw new IllegalStateException("setApplicationHidden(" + hidden + ") was refused for " + pkg);
        }
    }

    /** Starts the player; in kiosk mode into lock task mode again, as the launcher's own kiosk start does. */
    private void launch(String pkg) {
        Intent intent = context.getPackageManager().getLaunchIntentForPackage(pkg);
        if (intent == null) {
            throw new IllegalStateException("the package " + pkg + " has no launch activity");
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        Bundle options = null;
        if (ProUtils.kioskModeRequired(context) && Utils.isDeviceOwner(context)) {
            KioskController.applyAllowedPackages(context, pkg, false);
            KioskController.applyFeatures(context);
            options = ActivityOptions.makeBasic().setLockTaskEnabled(true).toBundle();
        }
        context.startActivity(intent, options);
    }
}
