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

import java.lang.reflect.Method;

/** Reads the boot state of this device: BOOT_COUNT if the ROM has it, uptime, clock, boot reason (no root needed). */
public final class BootInfo {

    private static final String[] REASON_PROPS = {"sys.boot.reason", "ro.boot.bootreason", "persist.sys.boot.reason"};

    private BootInfo() {
    }

    public static BootSnapshot now(Context context) {
        long count = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        return new BootSnapshot(count, SystemClock.elapsedRealtime(), System.currentTimeMillis(), bootReason());
    }

    /** First non-empty of the boot reason properties; null when none is readable. Public: also used by launcher.boot. */
    public static String bootReason() {
        for (String p : REASON_PROPS) {
            String v = systemProperty(p);
            if (v != null && !v.isEmpty()) {
                return v;
            }
        }
        return null;
    }

    private static String systemProperty(String name) {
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
