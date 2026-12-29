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

package com.hmdm.launcher.impressbox.adb;

import com.hmdm.launcher.impressbox.ServerSettings;
import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.AdbKeeper;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.impressbox.command.BootInfo;
import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandHandler;
import com.hmdm.launcher.impressbox.command.CommandOutcome;
import com.hmdm.launcher.impressbox.command.HandlerRegistry;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import com.hmdm.launcher.impressbox.shell.AdbPortProof;
import com.hmdm.launcher.impressbox.shell.AdbShell;
import com.hmdm.launcher.impressbox.shell.ShellPrivilege;

import java.util.Map;

/**
 * Android side of the on-demand ADB session: wires {@link AdbSessionManager} to the device (settings, /proc, the
 * keeper), to the events queue and to the files under files/impressbox/adb/. One per process.
 */
public final class AdbSessionService {

    private static final String SETTING_ADB_MODE = "adb_mode";
    private static final long PORT_WAIT_MS = 6000;
    private static final long PORT_POLL_MS = 500;
    // Settings.Global.ADB_WIFI_ENABLED is hidden API (Android 11+)
    private static final String ADB_WIFI_ENABLED = "adb_wifi_enabled";

    private static volatile AdbSessionService instance;

    private final Context context;
    private final AdbSessionManager manager;

    private AdbSessionService(Context appContext) {
        context = appContext;
        File dir = new File(appContext.getFilesDir(), "impressbox/adb");
        manager = new AdbSessionManager(new AdbSessionStore(new File(dir, "session.json")),
                new HmdmContactStore(new File(dir, "hmdm-contact.txt")), new AndroidDevice(), new AndroidEvents());
    }

    public static AdbSessionService get(Context context) {
        AdbSessionService s = instance;
        if (s == null) {
            synchronized (AdbSessionService.class) {
                if (instance == null) {
                    instance = new AdbSessionService(context.getApplicationContext());
                }
                s = instance;
            }
        }
        return s;
    }

    /** End of the open session (epoch ms), 0 when none or before the service exists. Takes no lock (volatile copy): for the status heartbeat, any thread. */
    public static long currentExpiryMs() {
        AdbSessionService s = instance;
        return s == null ? 0 : s.manager.activeExpiryMs();
    }

    public AdbSessionManager manager() {
        return manager;
    }

    /** Registers {@code adbSession} (the executor has already checked caller, Android version, device owner and limit). */
    public static void register(Context context, HandlerRegistry registry) {
        final AdbSessionService svc = get(context);
        CommandHandler h = r -> {
            int minutes = r.args == null ? -1 : r.args.path("minutes").asInt(-1);
            return CommandOutcome.done(svc.manager.handle(r.id, r.actor, minutes,
                    svc.setting(OnOffSetting.REMOTE_SHELL), svc.setting(SETTING_ADB_MODE)));
        };
        registry.register("adbSession", h);
    }

    /**
     * HMDM answered (config update or device info upload succeeded): resets the dead-man clock and the failure count.
     * When the dead-man rule was holding ADB open, the keeper looks again at once. Callable from the main thread: the work
     * (manager monitor, file write) runs on the keeper thread. Never throws.
     */
    public static void hmdmAnswered(final Context context) {
        postToKeeper(context, "record the HMDM contact", new Runnable() {
            @Override
            public void run() {
                if (get(context).manager.hmdmAnswered()) {
                    AdbKeeper.scheduleEnsure(context, 0);
                }
            }
        });
    }

    /** A configuration update succeeded: as {@link #hmdmAnswered}, and the keeper always applies the (maybe new) settings now. Main thread safe, never throws. */
    public static void configUpdated(final Context context) {
        postToKeeper(context, "apply the configuration", new Runnable() {
            @Override
            public void run() {
                get(context).manager.hmdmAnswered();
                AdbKeeper.scheduleEnsure(context, 0);
            }
        });
    }

    /** An attempt to reach HMDM failed (server or network error). Counts for the dead-man rule. Main thread safe, never throws. */
    public static void hmdmFailed(final Context context) {
        postToKeeper(context, "record the HMDM failure", new Runnable() {
            @Override
            public void run() {
                get(context).manager.hmdmFailed();
            }
        });
    }

    private static void postToKeeper(final Context context, final String what, final Runnable work) {
        try {
            AdbKeeper.postToKeeper(new Runnable() {
                @Override
                public void run() {
                    try {
                        work.run();
                    } catch (RuntimeException e) {
                        Log.w(Const.LOG_TAG, "ADB: cannot " + what + ": " + e.getMessage());
                    }
                }
            });
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, "ADB: cannot queue: " + what + ": " + e.getMessage());
        }
    }

    /** Value of a launcher setting from the HMDM configuration, null when absent or unreadable. */
    public String setting(String key) {
        try {
            return ServerSettings.get(context, key);
        } catch (Exception e) {
            Log.w(Const.LOG_TAG, "ADB: cannot read " + key + ": " + e.getMessage());
            return null;
        }
    }

    private final class AndroidDevice implements AdbSessionManager.Device {
        @Override
        public void applySession(long expiresAtMs) {
            AdbKeeper.setSession(context, expiresAtMs);
        }

        @Override
        public AdbSessionManager.Observation observe(boolean waitForPort) {
            boolean adb = Settings.Global.getInt(context.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1;
            boolean wifi = Settings.Global.getInt(context.getContentResolver(), ADB_WIFI_ENABLED, 0) == 1;
            long deadline = SystemClock.elapsedRealtime() + PORT_WAIT_MS;
            while (true) {
                String[] source = new String[1];
                AdbPortProof.State port = listening(source);
                // an answering port is an answer even when unproven: waiting does not make the key authorised
                if (port != AdbPortProof.State.CLOSED || !waitForPort || !adb || SystemClock.elapsedRealtime() >= deadline) {
                    return new AdbSessionManager.Observation(adb, port, wifi, source[0]);
                }
                try {
                    Thread.sleep(PORT_POLL_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new AdbSessionManager.Observation(adb, AdbPortProof.State.CLOSED, wifi, source[0]);
                }
            }
        }

        @Override
        public BootSnapshot boot() {
            return BootInfo.now(context);
        }

        @Override
        public long nowMs() {
            return System.currentTimeMillis();
        }

        @Override
        public boolean afterAdbd() {
            return com.hmdm.launcher.impressbox.adb.fence.AndroidFence.get(context).afterAdbd();
        }

        @Override
        public long elapsedMs() {
            return SystemClock.elapsedRealtime();
        }

        @Override
        public void scheduleCheck(long delayMs) {
            AdbKeeper.scheduleEnsure(context, delayMs);
        }
    }

    /**
     * Is adbd listening on 5555? /proc/net/tcp and tcp6 first (a normal app may not read them on Android 10+), else a
     * local connect. Either way only the shell package's peer proof makes it "listening": an app that merely accepts
     * connections there is not adbd. The result is proven / answers-unproven / not listening. source[0] says which table answered; "+unproven" marks a port that answers
     * without the proof.
     */
    private AdbPortProof.State listening(String[] source) {
        String t4 = readProc("/proc/net/tcp");
        String t6 = readProc("/proc/net/tcp6");
        boolean accepts;
        if (t4 != null || t6 != null) {
            source[0] = "proc";
            accepts = ProcNetTcp.listening(ProcNetTcp.ADB_PORT, t4, t6);
            if (!accepts) {
                // a table that is readable but empty of ours is an answer too, but a cheap connect confirms it
                accepts = connects();
            }
        } else {
            source[0] = "connect";
            accepts = connects();
        }
        AdbShell shell = ShellPrivilege.get(context).shell();
        AdbPortProof.State state = AdbPortProof.judge(accepts, shell::probe, shell::probeNow);
        if (state == AdbPortProof.State.UNPROVEN) {
            source[0] += "+unproven";
        }
        return state;
    }

    private static boolean connects() {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", ProcNetTcp.ADB_PORT), 500);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                socket.close();
            } catch (Exception e) {
                // ignore
            }
        }
    }

    private static String readProc(String path) {
        try {
            File f = new File(path);
            return f.canRead() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.US_ASCII) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private final class AndroidEvents implements AdbSessionManager.Events {
        @Override
        public void emit(String type, String severity, String message, Map<String, Object> payload) {
            Log.i(Const.LOG_TAG, "ADB event " + type + ": " + message);
            ElkLog.event(context, type, severity, message, payload);
        }
    }
}
