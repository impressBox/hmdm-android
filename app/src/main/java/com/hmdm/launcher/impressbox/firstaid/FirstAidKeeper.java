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

package com.hmdm.launcher.impressbox.firstaid;

import com.hmdm.launcher.impressbox.AdbKeeper;
import com.hmdm.launcher.impressbox.AdminScreens;
import com.hmdm.launcher.impressbox.OperatorActivity;
import com.hmdm.launcher.impressbox.ServerSettings;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.impressbox.command.CallerType;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandRequest;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.command.CommandRuntime;
import com.hmdm.launcher.impressbox.command.player.PlayerConfirmation;
import com.hmdm.launcher.impressbox.command.player.PlayerProbe;
import com.hmdm.launcher.impressbox.command.player.PlayerResolver;
import com.hmdm.launcher.impressbox.LauncherTicker;
import com.hmdm.launcher.impressbox.KioskSuspension;
import com.hmdm.launcher.json.ServerConfig;
import com.hmdm.launcher.pro.ProUtils;
import com.hmdm.launcher.util.RemoteLogger;
import com.hmdm.launcher.Const;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Android side of first aid (P6.1): reads the player, asks {@link FirstAidRules}, reports, and in act mode runs
 * {@code startPlayer} / {@code restartPlayer} through the same {@link com.hmdm.launcher.impressbox.command.CommandExecutor}
 * as the remote commands, with actor {@code launcher-first-aid} (so the limits, the events and the 2-minute start log are
 * shared). There is no loop of its own: the check rides on the launcher-wide {@link LauncherTicker}, which does not depend on
 * the log pipeline, so first aid runs whenever first_aid_mode is not off, with or without a log server. Its events are
 * kept in the local queue even while elk_enabled is off (ElkLog.eventKeepLocal; with no log address in the build they are
 * dropped). The command itself runs on a short-lived thread, so the ticker is never held up by a restart that waits up to
 * 60 s for the player.
 * Settings (HMDM configuration, application settings of the launcher): {@code first_aid_mode} off | observe | act
 * (default off), {@code first_aid_start_after_s} (30-600, default 60), {@code first_aid_health_silent_min} (2-60,
 * default 5), {@code first_aid_allowed_foreground} (comma separated packages that may be in front instead of the player),
 * {@code first_aid_without_kiosk} off | start (default off): start a dead player also where kiosk mode is off.
 */
public final class FirstAidKeeper {

    public static final String SETTING_MODE = "first_aid_mode";
    public static final String SETTING_START_AFTER = "first_aid_start_after_s";
    public static final String SETTING_HEALTH_SILENT = "first_aid_health_silent_min";
    public static final String SETTING_ALLOWED_FOREGROUND = "first_aid_allowed_foreground";
    public static final String SETTING_WITHOUT_KIOSK = "first_aid_without_kiosk";

    static final long FIRST_DELAY_MS = 90_000L;
    static final long PERIOD_MS = 20_000L;
    private static final int WAIT_SECONDS = 60;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicBoolean BUSY = new AtomicBoolean();

    private static volatile FirstAidLoop loop;

    private FirstAidKeeper() {
    }

    /** Called once from App.onCreate (more calls change nothing): registers the check on the launcher's ticker. */
    public static synchronized void start(final Context context) {
        if (loop != null) {
            return;
        }
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        FirstAidRules rules = new FirstAidRules(new FileActionStore(new File(app.getFilesDir(), "impressbox/firstaid/actions.txt")));
        final FirstAidLoop l = new FirstAidLoop(rules, new AndroidEnvironment(app), new FirstAidLoop.Sink() {
            @Override
            public void report(FirstAidDecision d, String playerPackage) {
                ElkLog.eventKeepLocal(app, FirstAidEvents.decision(d, playerPackage)); // before the action
            }

            @Override
            public void act(FirstAidDecision d) {
                run(app, d);
            }
        });
        loop = l;
        LauncherTicker.shared().register("first-aid", FIRST_DELAY_MS, PERIOD_MS, new Runnable() {
            @Override
            public void run() {
                l.tick();
            }
        });
    }

    /** For launcher.status: the mode in force. */
    public static String mode() {
        FirstAidLoop l = loop;
        return l == null ? FirstAidMode.OFF.wire : l.mode();
    }

    /** For launcher.status: actions in the last 60 minutes (real in act mode, counted in observe mode). */
    public static int restartsLastHour() {
        FirstAidLoop l = loop;
        return l == null ? 0 : l.actionsLastHour(System.currentTimeMillis());
    }

    private static final class AndroidEnvironment implements FirstAidLoop.Environment {
        private final Context context;
        private final HealthPortFlag healthFlag;
        private volatile String observedPackage;
        private volatile long observedVersionCode = -1;
        private volatile String observedTop;

        AndroidEnvironment(Context context) {
            this.context = context;
            this.healthFlag = new HealthPortFlag(new File(context.getFilesDir(), "impressbox/firstaid/health-port-seen.txt"));
        }

        @Override
        public FirstAidSnapshot snapshot() {
            String pkg = observedPackage;
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            boolean interactive = pm == null || pm.isInteractive();
            return new FirstAidSnapshot(ProUtils.kioskModeRequired(context),
                    AdbKeeper.sessionExpiresAtMs() > System.currentTimeMillis(), AdminScreens.shared().inFront(), interactive,
                    OperatorActivity.shared().agoMs(), pkg != null && healthFlag.seen(pkg, observedVersionCode), BUSY.get(),
                    kioskOffByConfig(), otherAppInFront(pkg));
        }

        private boolean kioskOffByConfig() {
            ServerConfig config = SettingsHelper.getInstance(context).getConfig();
            return config != null && !config.isKioskMode() && !KioskSuspension.isActive();
        }

        // Only what is known counts: without usage access the package in front is unknown and this is false
        private boolean otherAppInFront(String player) {
            String top = observedTop;
            return top != null && !top.equals(player) && !top.equals(context.getPackageName())
                    && !config().allowedForeground.contains(top) && !isHomeScreen(top);
        }

        private boolean isHomeScreen(String pkg) {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(pkg);
            for (ResolveInfo info : context.getPackageManager().queryIntentActivities(home, 0)) {
                if (info.priority >= 0) { // the Settings app has a fallback home of priority -1000: a person in Settings is not "home"
                    return true;
                }
            }
            return false;
        }

        private long versionCodeOf(String pkg) {
            try {
                PackageInfo info = context.getPackageManager().getPackageInfo(pkg, 0);
                return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? info.getLongVersionCode() : info.versionCode;
            } catch (Exception e) {
                return -1; // not installed or not readable: a version that never matches a stored flag by accident
            }
        }

        @Override
        public FirstAidConfig config() {
            SettingsHelper settings = SettingsHelper.getInstance(context);
            return FirstAidConfig.fromSettings(ServerSettings.get(settings, context, SETTING_MODE),
                    ServerSettings.get(settings, context, SETTING_START_AFTER), ServerSettings.get(settings, context, SETTING_HEALTH_SILENT),
                    ServerSettings.get(settings, context, SETTING_ALLOWED_FOREGROUND), playerExpected(context, settings),
                    ServerSettings.get(settings, context, SETTING_WITHOUT_KIOSK));
        }

        @Override
        public FirstAidObservation observe() {
            SettingsHelper settings = SettingsHelper.getInstance(context);
            ServerConfig config = settings.getConfig();
            String pkg = PlayerResolver.resolve(config == null ? null : config.getMainApp(), context.getPackageName());
            PlayerProbe probe = new PlayerProbe(context, pkg);
            boolean healthy = probe.healthy();
            observedPackage = pkg;
            observedVersionCode = versionCodeOf(pkg);
            if (healthy) {
                healthFlag.markSeen(pkg, observedVersionCode);
            }
            int pid = probe.pid();
            FirstAidObservation.Process process = pid > 0 ? FirstAidObservation.Process.PRESENT
                    : pid == PlayerConfirmation.PID_NOT_RUNNING ? FirstAidObservation.Process.GONE
                    : FirstAidObservation.Process.UNKNOWN;
            String top = probe.topPackage();
            observedTop = top;
            return new FirstAidObservation(SystemClock.elapsedRealtime(), System.currentTimeMillis(), pkg,
                    process, healthy, probe.foreground(), top);
        }
    }

    private static boolean playerExpected(Context context, SettingsHelper settings) {
        ServerConfig config = settings.getConfig();
        String main = config == null ? null : config.getMainApp();
        boolean hasMain = main != null && !main.trim().isEmpty() && !main.trim().equals(context.getPackageName());
        return hasMain || ProUtils.kioskModeRequired(context);
    }

    private static void run(final Context context, final FirstAidDecision d) {
        if (!BUSY.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ObjectNode args = MAPPER.createObjectNode();
                    args.put("decisionId", d.decisionId);
                    args.put("waitSeconds", WAIT_SECONDS);
                    CommandRequest req = new CommandRequest(d.decisionId, d.action.command, args, FirstAidEvents.ACTOR,
                            CallerType.FIRST_AID);
                    CommandRuntime rt = CommandRuntime.get(context);
                    long began = SystemClock.elapsedRealtime();
                    CommandResult res = rt.executor().execute(req, rt.pushHandlers);
                    long afterSec = (SystemClock.elapsedRealtime() - began) / 1000;
                    String method = res.data == null ? null : res.data.path("method").asText(null);
                    boolean recovered = FirstAidEvents.recovered(res.code == CommandCode.OK, res.data);
                    ElkLog.eventKeepLocal(context, FirstAidEvents.result(d, recovered, FirstAidEvents.methodOf(d.action, method),
                            afterSec, recovered ? null : res.code + ": " + res.message));
                    RemoteLogger.log(context, Const.LOG_INFO, "IBFIRSTAID " + d.decisionId + " " + d.action.command + " -> "
                            + res.code);
                } catch (RuntimeException e) {
                    RemoteLogger.log(context, Const.LOG_WARN, "IBFIRSTAID " + d.decisionId + " failed: " + e);
                } finally {
                    BUSY.set(false);
                }
            }
        }, "impressbox-first-aid");
        t.setDaemon(true);
        t.start();
    }
}
