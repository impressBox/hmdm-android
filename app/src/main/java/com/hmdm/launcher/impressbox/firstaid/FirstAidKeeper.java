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

import com.hmdm.launcher.impressbox.ServerSettings;
import android.content.Context;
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
import com.hmdm.launcher.impressbox.events.ElkUploader;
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
 * shared). There is no loop of its own: the check rides on the ELK uploader's thread ({@link ElkUploader#every}), like the
 * status heartbeat, so it runs only while the log pipeline exists. The command itself runs on a short-lived thread, so
 * an upload is never held up by a restart that waits up to 60 s for the player.
 * Settings (HMDM configuration, application settings of the launcher): {@code first_aid_mode} off | observe | act
 * (default off), {@code first_aid_start_after_s} (30-600, default 60), {@code first_aid_health_silent_min} (2-60,
 * default 5), {@code first_aid_allowed_foreground} (comma separated packages that may be in front instead of the player).
 */
public final class FirstAidKeeper {

    public static final String SETTING_MODE = "first_aid_mode";
    public static final String SETTING_START_AFTER = "first_aid_start_after_s";
    public static final String SETTING_HEALTH_SILENT = "first_aid_health_silent_min";
    public static final String SETTING_ALLOWED_FOREGROUND = "first_aid_allowed_foreground";

    static final long FIRST_DELAY_MS = 90_000L;
    static final long PERIOD_MS = 20_000L;
    private static final int WAIT_SECONDS = 60;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicBoolean BUSY = new AtomicBoolean();

    private static volatile FirstAidRules rules;
    private static volatile String modeNow = FirstAidMode.OFF.wire;

    private FirstAidKeeper() {
    }

    /** Called once, when the uploader is created. */
    public static void start(final Context context, ElkUploader uploader) {
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        rules = new FirstAidRules(new FileActionStore(new File(app.getFilesDir(), "impressbox/firstaid/actions.txt")));
        uploader.every(FIRST_DELAY_MS, PERIOD_MS, new Runnable() {
            @Override
            public void run() {
                tick(app);
            }
        });
    }

    /** For launcher.status: the mode in force. */
    public static String mode() {
        return modeNow;
    }

    /** For launcher.status: actions in the last 60 minutes (real in act mode, counted in observe mode). */
    public static int restartsLastHour() {
        FirstAidRules r = rules;
        return r == null ? 0 : r.actionsLastHour(System.currentTimeMillis());
    }

    // Worker thread of the uploader
    static void tick(Context context) {
        FirstAidRules r = rules;
        if (r == null) {
            return;
        }
        SettingsHelper settings = SettingsHelper.getInstance(context);
        String own = context.getPackageName();
        FirstAidConfig cfg = FirstAidConfig.fromSettings(ServerSettings.get(settings, context, SETTING_MODE),
                ServerSettings.get(settings, context, SETTING_START_AFTER), ServerSettings.get(settings, context, SETTING_HEALTH_SILENT),
                ServerSettings.get(settings, context, SETTING_ALLOWED_FOREGROUND), playerExpected(context, settings));
        modeNow = cfg.mode.wire;
        if (cfg.mode == FirstAidMode.OFF || !cfg.playerExpected) {
            r.tick(cfg, null); // the rules end their timers before they look at the observation
            return;
        }
        ServerConfig config = settings.getConfig();
        String pkg = PlayerResolver.resolve(config == null ? null : config.getMainApp(), own);
        PlayerProbe probe = new PlayerProbe(context, pkg);
        boolean healthy = probe.healthy();
        int pid = probe.pid();
        FirstAidObservation.Process process = pid > 0 ? FirstAidObservation.Process.PRESENT
                : pid == PlayerConfirmation.PID_NOT_RUNNING ? FirstAidObservation.Process.GONE
                : FirstAidObservation.Process.UNKNOWN;
        FirstAidObservation obs = new FirstAidObservation(SystemClock.elapsedRealtime(), System.currentTimeMillis(), pkg,
                process, healthy, probe.foreground(), probe.topPackage());
        FirstAidDecision d = r.tick(cfg, obs);
        if (!d.report()) {
            return;
        }
        ElkLog.event(context, FirstAidEvents.decision(d, pkg)); // before the action
        if (d.kind == FirstAidDecision.Kind.ACT) {
            run(context, d);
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
                    boolean recovered = res.code == CommandCode.OK;
                    ElkLog.event(context, FirstAidEvents.result(d, recovered, FirstAidEvents.methodOf(d.action, method),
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
