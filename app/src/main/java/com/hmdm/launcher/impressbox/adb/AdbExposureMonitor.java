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

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.impressbox.shell.AdbExposureProbe;
import com.hmdm.launcher.impressbox.shell.ShellPrivilege;

import java.io.File;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Android side of the ADB exposure self-report (see {@link AdbExposure}): reads the facts, probes 127.0.0.1:5555 and every
 * own IPv4 address with {@link AdbExposureProbe} (first reply to CNXN only, never the public key), keeps the last result and
 * sends an event when it changes. Blocking (sockets, at most about 2 s): call from a worker thread, never the main thread.
 */
public final class AdbExposureMonitor {

    private static final String TAG = "AdbExposureMonitor";
    private static final String[] SU_PATHS = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/vendor/bin/su",
            "/system/sbin/su", "/su/bin/su", "/odm/bin/su", "/product/bin/su"};

    private static AdbExposure.Cache cache;

    private AdbExposureMonitor() {
    }

    private static synchronized AdbExposure.Cache cache(final Context context) {
        if (cache == null) {
            final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            cache = new AdbExposure.Cache(() -> measure(app), System::currentTimeMillis, (previous, now) -> {
                Map<String, Object> payload = AdbExposure.toMap(now);
                if (previous != null) {
                    payload.put("previous", AdbExposure.previousMap(previous));
                }
                ElkLog.event(app, AdbExposure.EVENT_TYPE, AdbExposure.anyKeyless(now) ? "warn" : "info",
                        AdbExposure.message(now), payload);
            });
        }
        return cache;
    }

    /** The last measurement if younger than {@code maxAgeMs}, else a new one. Never null, never throws. */
    public static AdbExposure.Report get(Context context, long maxAgeMs) {
        try {
            return cache(context).get(maxAgeMs);
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, TAG + ": measurement failed: " + e.getMessage());
            return null;
        }
    }

    /** The periodic task: measure when the last result is 30 minutes old (sends the event when it changed). */
    public static void tick(Context context) {
        get(context, AdbExposure.PERIOD_MS);
    }

    static AdbExposure.Report measure(Context context) {
        AdbExposure.Facts facts = facts(context);
        List<AdbExposure.Iface> ifaces = interfaces();
        List<String[]> targets = AdbExposure.targets(ifaces);
        List<String> hosts = new ArrayList<>();
        hosts.add("127.0.0.1");
        for (String[] t : targets) {
            hosts.add(t[1]);
        }
        Map<String, AdbExposureProbe.State> states = AdbExposureProbe.probeAll(hosts, AdbExposure.PORT,
                AdbExposureProbe.PER_ADDRESS_MS);
        List<AdbExposure.Address> addresses = new ArrayList<>();
        for (String[] t : targets) {
            AdbExposureProbe.State st = states.get(t[1]);
            addresses.add(new AdbExposure.Address(t[0], AdbExposure.kindOf(t[0]), t[1],
                    (st == null ? AdbExposureProbe.State.UNKNOWN : st).value));
        }
        AdbExposureProbe.State lo = states.get("127.0.0.1");
        return new AdbExposure.Report(System.currentTimeMillis(), (lo == null ? AdbExposureProbe.State.UNKNOWN : lo).value,
                addresses, ifaces, facts);
    }

    private static AdbExposure.Facts facts(Context context) {
        AdbExposure.Facts f = new AdbExposure.Facts();
        f.buildType = Build.TYPE;
        try {
            String d = ShellPrivilege.systemProperty("ro.debuggable");
            if (d != null && !d.isEmpty()) {
                f.debuggable = "1".equals(d.trim());
            }
        } catch (RuntimeException ignored) {
            // not readable: left out
        }
        try {
            f.adbEnabled = Settings.Global.getInt(context.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1;
        } catch (RuntimeException ignored) {
            // not readable: left out
        }
        for (String p : SU_PATHS) {
            try {
                if (new File(p).exists()) {
                    f.suPresent = true;
                    break;
                }
            } catch (RuntimeException ignored) {
                // next path
            }
        }
        return f;
    }

    private static List<AdbExposure.Iface> interfaces() {
        List<AdbExposure.Iface> out = new ArrayList<>();
        try {
            List<NetworkInterface> all = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : all) {
                if (ni.isLoopback()) {
                    continue;
                }
                List<String> v4 = new ArrayList<>();
                List<String> v6 = new ArrayList<>();
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) {
                        v4.add(a.getHostAddress());
                    } else if (a instanceof Inet6Address) {
                        String h = a.getHostAddress();
                        int zone = h.indexOf('%');
                        if (zone >= 0) {
                            h = h.substring(0, zone);
                        }
                        if (AdbExposure.usableIpv6(h)) {
                            v6.add(h);
                        }
                    }
                }
                if (!v4.isEmpty() || !v6.isEmpty()) {
                    out.add(new AdbExposure.Iface(ni.getName(), ni.isUp(), v4, v6));
                }
            }
        } catch (Exception e) {
            Log.w(Const.LOG_TAG, TAG + ": interfaces not readable: " + e.getMessage());
        }
        return out;
    }
}
