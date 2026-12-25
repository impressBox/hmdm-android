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
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;

import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.safemode.SafeMode;
import com.hmdm.launcher.impressbox.safemode.SafeModeGuard;
import com.hmdm.launcher.impressbox.command.CommandEvents;
import com.hmdm.launcher.impressbox.events.ElkFilter;
import com.hmdm.launcher.impressbox.events.ElkHttpTransport;
import com.hmdm.launcher.impressbox.events.ElkUploader;
import com.hmdm.launcher.impressbox.events.EventDocuments;
import com.hmdm.launcher.impressbox.events.EventQueue;
import com.hmdm.launcher.impressbox.events.EventSpec;
import com.hmdm.launcher.impressbox.events.FileSequence;
import com.hmdm.launcher.impressbox.identity.PlayerDeviceIdProvider;
import com.hmdm.launcher.impressbox.status.StatusHeartbeat;

import java.io.File;
import java.util.Random;
import java.util.TimeZone;

/**
 * impressBox: sends the launcher's log lines to the log server the player uses (docs/launcher-events.md).
 *
 * RemoteLogger.log calls {@link #onLog} for every line. The lines are queued in a file and uploaded by
 * {@link ElkUploader} on a thread of its own. Everything here is a no-op while BuildConfig.ELK_URL is empty.
 *
 * Launcher app settings (server: Applications > launcher settings):
 * - elk_enabled: "false" or "off" stops queuing and uploading (default on when the build has an address)
 * - elk_debug: "true" also sends DEBUG and VERBOSE lines
 */
public final class ElkLog {
    private static final String SETTING_ENABLED = "elk_enabled";
    private static final String SETTING_DEBUG = "elk_debug";

    private static ElkUploader uploader;
    private static EventDocuments documents;
    private static String documentsNumber;
    private static Context appContext;

    private ElkLog() {
    }

    public static boolean isConfigured() {
        return !BuildConfig.ELK_URL.isEmpty();
    }

    // No address in the build, or BARE safe mode (SAFE mode itself crashed): the uploader is not created
    private static boolean off() {
        return !isConfigured() || SafeMode.mode() == SafeModeGuard.Mode.BARE;
    }

    /** Called by RemoteLogger.log for every line. Never throws and never blocks on a file or the network. */
    public static void onLog(Context context, int level, String message) {
        if (off() || context == null || message == null) {
            return;
        }
        // command results and refusals have a document of their own (launcher.cmd.*); the line is for the devicelog
        if (CommandEvents.isDocumentedLine(message)) {
            return;
        }
        try {
            SettingsHelper settings = SettingsHelper.getInstance(context);
            String pkg = context.getPackageName();
            if (!ElkFilter.setting(ServerSettings.get(settings, context, SETTING_ENABLED), true)) {
                return;
            }
            boolean debugOn = ElkFilter.setting(ServerSettings.get(settings, context, SETTING_DEBUG), false);
            boolean mine = ElkFilter.needsCaller(level) && calledFromImpressbox();
            if (!ElkFilter.accept(level, mine, debugOn)) {
                return;
            }
            ElkUploader u = uploader(context);
            if (u != null) {
                u.log(ElkFilter.severity(level), message);
            }
        } catch (RuntimeException ignored) {
            // logging must never break the caller
        }
    }

    /**
     * Queues one structured event (docs/launcher-events.json) from any thread of the main process. Same switches
     * as {@link #onLog}. Never throws.
     */
    public static void event(Context context, String type, String severity, String message,
                             java.util.Map<String, ?> payload) {
        if (off() || context == null || type == null) {
            return;
        }
        try {
            SettingsHelper settings = SettingsHelper.getInstance(context);
            if (!ElkFilter.setting(ServerSettings.get(settings, context, SETTING_ENABLED), true)) {
                return;
            }
            ElkUploader u = uploader(context);
            if (u != null) {
                u.event(type, severity, message, payload);
            }
        } catch (RuntimeException ignored) {
            // events must never break the caller
        }
    }

    /**
     * As {@link #event(Context, EventSpec)} but the event also goes into the local queue while elk_enabled is off, so it is
     * sent if the switch is turned on later (first-aid decisions use it). The bound is the queue's own: the newest
     * {@link EventQueue#DEFAULT_MAX_RECORDS} documents / {@link EventQueue#DEFAULT_MAX_BYTES} bytes, older ones are dropped and
     * counted. A build with no log address has no queue: the event is dropped. Never throws.
     */
    public static void eventKeepLocal(Context context, EventSpec spec) {
        if (spec == null || off() || context == null) {
            return;
        }
        try {
            ElkUploader u = uploader(context);
            if (u != null) {
                u.event(spec.type, spec.severity, spec.message, spec.payload, true);
            }
        } catch (RuntimeException ignored) {
            // events must never break the caller
        }
    }

    /**
     * Queues the chunks of a command's long output (see {@link ElkUploader#diag}). Blocks until they are in the queue:
     * call it from a command worker thread, never from the uploader's own thread. Returns null when the log pipeline is
     * off (no address in the build, or elk_enabled off), else section name to {chunks, bytes}.
     */
    public static java.util.Map<String, int[]> diag(Context context, String diagId, String cmd, String actor,
                                                    java.util.Map<String, String> texts,
                                                    java.util.Set<String> truncated) {
        if (off() || context == null) {
            return null;
        }
        try {
            SettingsHelper settings = SettingsHelper.getInstance(context);
            if (!ElkFilter.setting(ServerSettings.get(settings, context, SETTING_ENABLED), true)) {
                return null;
            }
            ElkUploader u = uploader(context);
            return u == null ? null : u.diag(diagId, cmd, actor, texts, truncated);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Same as above for a finished {@link EventSpec} of the P1.3 builders. */
    public static void event(Context context, EventSpec spec) {
        if (spec != null) {
            event(context, spec.type, spec.severity, spec.message, spec.payload);
        }
    }

    // The first frame outside RemoteLogger and this class is the code that wrote the line
    private static boolean calledFromImpressbox() {
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            String c = e.getClassName();
            if (c.equals(ElkLog.class.getName()) || c.equals("com.hmdm.launcher.util.RemoteLogger")) {
                continue;
            }
            return ElkFilter.isImpressboxClass(c);
        }
        return false;
    }

    private static synchronized ElkUploader uploader(Context context) {
        if (uploader != null) {
            return uploader;
        }
        appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final File dir = new File(appContext.getFilesDir(), "elk");
        // the queue is built on the uploader's own thread (it reads the file, which can be slow): early lines wait for it
        ElkUploader.QueueFactory queueFactory = new ElkUploader.QueueFactory() {
            @Override
            public EventQueue create() {
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    return null;
                }
                return new EventQueue(dir, EventQueue.DEFAULT_MAX_RECORDS, EventQueue.DEFAULT_MAX_BYTES);
            }
        };
        final FileSequence sequence = new FileSequence(new File(dir, "events.seq"));
        final EventDocuments.Clock clock = new EventDocuments.Clock() {
            @Override
            public long nowMs() {
                return System.currentTimeMillis();
            }
        };
        ElkUploader u = new ElkUploader(queueFactory, new ElkUploader.Documents() {
            @Override
            public EventDocuments current() {
                return currentDocuments(sequence, clock);
            }
        }, new ElkHttpTransport(BuildConfig.ELK_URL, 10_000, 30_000), new ElkUploader.Conditions() {
            @Override
            public boolean enabled() {
                return ElkFilter.setting(ServerSettings.get(appContext, SETTING_ENABLED), true);
            }

            @Override
            public ElkUploader.Network network() {
                return networkState(appContext);
            }
        }, clock, new Random(), new ElkUploader.Timing());
        u.start();
        // impressBox: launcher.status every 15 minutes on the launcher-wide ticker (P1.4). First aid is registered by App, not here.
        StatusHeartbeat.start(appContext, u);
        uploader = u;
        return u;
    }

    // Worker thread only. Built again when the device number changes (first sync).
    private static EventDocuments currentDocuments(FileSequence sequence, EventDocuments.Clock clock) {
        String number = SettingsHelper.getInstance(appContext).getDeviceId();
        if (documents == null || !number.equals(documentsNumber)) {
            documents = new EventDocuments(number, DeviceSetup.getSerialNumber(), BuildConfig.VERSION_NAME, sequence,
                    clock, TimeZone.getDefault());
            documentsNumber = number;
        }
        // The player's deviceId (reported by the player, else computed: P1.11/P5.2) on every document once known (P1.11b/c)
        try {
            documents.setDeviceId(PlayerDeviceIdProvider.get(appContext));
        } catch (RuntimeException e) {
            // keep the last known value; events without deviceId are still fine
        }
        return documents;
    }

    static ElkUploader.Network networkState(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null || cm.getActiveNetwork() == null) {
                return ElkUploader.Network.OFFLINE;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return ElkUploader.Network.OFFLINE;
            }
            return cm.isActiveNetworkMetered() ? ElkUploader.Network.METERED : ElkUploader.Network.UNMETERED;
        } catch (RuntimeException e) {
            return ElkUploader.Network.OFFLINE;
        }
    }
}
