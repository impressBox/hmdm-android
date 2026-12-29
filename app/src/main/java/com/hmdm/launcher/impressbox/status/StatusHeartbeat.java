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
package com.hmdm.launcher.impressbox.status;

import android.content.Context;

import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.impressbox.LauncherTicker;
import com.hmdm.launcher.impressbox.adb.AdbExposure;
import com.hmdm.launcher.impressbox.adb.AdbExposureMonitor;
import com.hmdm.launcher.impressbox.events.ElkUploader;
import com.hmdm.launcher.impressbox.events.EventDocuments;

/**
 * The launcher.status heartbeat: one event every 15 minutes (docs/launcher-events.md). It rides on the launcher-wide {@link LauncherTicker}
 * and is registered when the uploader is created, so nothing runs while the build has no log address. The first one goes out 2 minutes after the uploader starts (the launcher and the player are still settling right
 * after a boot); P1.3 sends the "right after boot" one together with launcher.boot if it wants an earlier one.
 */
public final class StatusHeartbeat {

    public static final long PERIOD_MS = 15 * 60_000L;
    public static final long FIRST_DELAY_MS = 2 * 60_000L;

    private StatusHeartbeat() {
    }

    /** Called once, when the uploader is created. */
    public static void start(final Context context, final ElkUploader uploader) {
        LauncherTicker.shared().register("status", FIRST_DELAY_MS, PERIOD_MS, new Runnable() {
            @Override
            public void run() {
                sendNow(context, uploader);
            }
        });
        // ADB exposure self-report: measures every 30 minutes and sends an event when the answer changed
        LauncherTicker.shared().register("adbExposure", FIRST_DELAY_MS, AdbExposure.PERIOD_MS, new Runnable() {
            @Override
            public void run() {
                AdbExposureMonitor.tick(context);
            }
        });
    }

    /** Collects and queues one status event now. Worker thread only (blocking reads). */
    public static void sendNow(Context context, ElkUploader uploader) {
        StatusSnapshot snapshot = StatusCollector.collect(context, uploader.pendingDocuments());
        ElkLog.event(context, StatusPayload.TYPE, EventDocuments.SEVERITY_INFO, StatusPayload.message(snapshot),
                StatusPayload.build(snapshot));
    }
}
