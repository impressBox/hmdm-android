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
import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.Process;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Looks at the player from outside: health port, foreground, process id. Nothing here changes anything.
 * The health port is the player's HealthServer on 127.0.0.1:3050, path /status (answers 200 when the JS side responds,
 * 429 when asked twice within a second, which also means alive). A raw socket is used so the cleartext rules of the
 * network security config do not apply to loopback.
 */
public final class PlayerProbe {

    static final int HEALTH_PORT = 3050;

    private final Context context;
    private final String pkg;

    public PlayerProbe(Context context, String pkg) {
        this.context = context;
        this.pkg = pkg;
    }

    public boolean healthy() {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", HEALTH_PORT), 1000);
            s.setSoTimeout(3000);
            OutputStream out = s.getOutputStream();
            out.write("GET /status HTTP/1.0\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = s.getInputStream();
            byte[] buf = new byte[16];
            int n = in.read(buf);
            if (n < 12) {
                return false;
            }
            String head = new String(buf, 0, n, StandardCharsets.US_ASCII);
            return head.startsWith("HTTP/1.") && (head.startsWith("200", 9) || head.startsWith("429", 9));
        } catch (Exception e) {
            return false;
        }
    }

    /** True / false when known, null when the launcher cannot tell (no usage access and no process list). */
    public Boolean foreground() {
        Boolean byUsage = foregroundByUsageStats();
        if (byUsage != null) {
            return byUsage;
        }
        ActivityManager.RunningAppProcessInfo p = findProcess();
        if (p != null) {
            return p.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
        }
        return null;
    }

    /** The process id, {@link PlayerConfirmation#PID_NOT_RUNNING} when the list is trustworthy and has none. */
    public int pid() {
        ActivityManager.RunningAppProcessInfo p = findProcess();
        if (p != null) {
            return p.pid;
        }
        return processListIsComplete() ? PlayerConfirmation.PID_NOT_RUNNING : PlayerConfirmation.PID_UNKNOWN;
    }

    /** impressBox P6.1: the package in front, null when unknown (needs usage access). Same source as {@link #foreground}. */
    public String topPackage() {
        return topByUsageStats();
    }

    private Boolean foregroundByUsageStats() {
        String top = topByUsageStats();
        return top == null ? null : top.equals(pkg);
    }

    private String topByUsageStats() {
        try {
            AppOpsManager ops = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null || ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(),
                    context.getPackageName()) != AppOpsManager.MODE_ALLOWED) {
                return null;
            }
            UsageStatsManager usm = (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) {
                return null;
            }
            long now = System.currentTimeMillis();
            UsageEvents events = usm.queryEvents(now - 3600_000L, now);
            UsageEvents.Event e = new UsageEvents.Event();
            String top = null;
            while (events.hasNextEvent()) {
                events.getNextEvent(e);
                int t = e.getEventType();
                if (t == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    top = e.getPackageName();
                } else if (t == UsageEvents.Event.MOVE_TO_BACKGROUND && e.getPackageName().equals(top)) {
                    top = null;
                }
            }
            return top;
        } catch (Exception ex) {
            return null;
        }
    }

    private ActivityManager.RunningAppProcessInfo findProcess() {
        List<ActivityManager.RunningAppProcessInfo> list = processes();
        if (list != null) {
            for (ActivityManager.RunningAppProcessInfo p : list) {
                if (pkg.equals(p.processName)) {
                    return p;
                }
            }
        }
        return null;
    }

    /** A normal app sees only its own processes; if another package shows up, the list is the real one. */
    private boolean processListIsComplete() {
        List<ActivityManager.RunningAppProcessInfo> list = processes();
        if (list == null) {
            return false;
        }
        for (ActivityManager.RunningAppProcessInfo p : list) {
            if (!p.processName.startsWith(context.getPackageName())) {
                return true;
            }
        }
        return false;
    }

    private List<ActivityManager.RunningAppProcessInfo> processes() {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        return am == null ? null : am.getRunningAppProcesses();
    }
}
