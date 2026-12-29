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

package com.hmdm.launcher.impressbox.command.diag;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Text of the status, packages, storage, network and permissions sections. Each builder takes plain facts that the
 * Android glue has read (null = could not be read) and writes "name: value" lines. Pure.
 */
public final class DiagText {

    private DiagText() {
    }

    public static String time(long ms) {
        if (ms <= 0) {
            return "unknown";
        }
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    public static String orUnknown(String s) {
        return s == null || s.isEmpty() ? "unknown" : s;
    }

    static String yesNo(Boolean b) {
        return b == null ? "unknown" : b ? "yes" : "no";
    }

    // ---- packages

    public static final class PackageFacts {
        public String role;
        public String pkg;
        public boolean installed;
        /** default | enabled | disabled | disabledUser | disabledUntilUsed | unknown */
        public String enabledState;
        public Boolean hidden;
        public Boolean suspended;
        public Boolean stopped;
        public String versionName;
        public long versionCode;
        public long firstInstallMs;
        public long lastUpdateMs;
        public int uid;
    }

    public static String packages(List<PackageFacts> list) {
        StringBuilder sb = new StringBuilder();
        for (PackageFacts p : list) {
            sb.append(p.role).append(": ").append(p.pkg).append('\n');
            if (!p.installed) {
                sb.append("  installed: no\n");
                continue;
            }
            sb.append("  installed: yes\n");
            sb.append("  enabled: ").append(orUnknown(p.enabledState)).append('\n');
            sb.append("  hidden: ").append(yesNo(p.hidden)).append('\n');
            sb.append("  suspended: ").append(yesNo(p.suspended)).append('\n');
            sb.append("  stopped: ").append(yesNo(p.stopped)).append('\n');
            sb.append("  version: ").append(orUnknown(p.versionName)).append(" (").append(p.versionCode).append(")\n");
            sb.append("  firstInstall: ").append(time(p.firstInstallMs)).append('\n');
            sb.append("  lastUpdate: ").append(time(p.lastUpdateMs)).append('\n');
            sb.append("  uid: ").append(p.uid).append('\n');
        }
        return sb.toString();
    }

    // ---- storage

    public static final class FolderSize {
        public final String path;
        public final long bytes;
        /** True when the scan stopped before the folder was counted completely. */
        public final boolean partial;

        public FolderSize(String path, long bytes, boolean partial) {
            this.path = path;
            this.bytes = bytes;
            this.partial = partial;
        }
    }

    public static final class VolumeFacts {
        public String name;
        public String path;
        public long totalBytes;
        public long freeBytes;
    }

    public static String storage(List<VolumeFacts> volumes, List<FolderSize> folders, int top) {
        StringBuilder sb = new StringBuilder();
        for (VolumeFacts v : volumes) {
            sb.append(v.name).append(": ").append(v.path).append(" free ").append(mib(v.freeBytes)).append(" of ")
                    .append(mib(v.totalBytes)).append(" (").append(v.totalBytes <= 0 ? "?" : (100 * v.freeBytes / v.totalBytes))
                    .append("% free)\n");
        }
        List<FolderSize> sorted = new ArrayList<>(folders);
        Collections.sort(sorted, new Comparator<FolderSize>() {
            @Override
            public int compare(FolderSize a, FolderSize b) {
                return a.bytes == b.bytes ? a.path.compareTo(b.path) : (a.bytes < b.bytes ? 1 : -1);
            }
        });
        sb.append("largest folders the launcher can see:\n");
        if (sorted.isEmpty()) {
            sb.append("  none\n");
        }
        for (int i = 0; i < sorted.size() && i < top; i++) {
            FolderSize f = sorted.get(i);
            sb.append("  ").append(mib(f.bytes)).append(f.partial ? "+" : "").append("  ").append(f.path).append('\n');
        }
        return sb.toString();
    }

    static String mib(long bytes) {
        if (bytes < 0) {
            return "unknown";
        }
        if (bytes >= 1L << 30) {
            return String.format(Locale.US, "%.2f GiB", bytes / (double) (1L << 30));
        }
        return String.format(Locale.US, "%.1f MiB", bytes / (double) (1L << 20));
    }

    // ---- network

    public static final class InterfaceFacts {
        public String name;
        public boolean up;
        public int mtu;
        public List<String> addresses = new ArrayList<>();
    }

    public static final class NetworkFacts {
        public List<InterfaceFacts> interfaces = new ArrayList<>();
        /** Name of the interface of the default network, null when none. */
        public String activeInterface;
        public String activeTransport;
        public Boolean validated;
        public String defaultRoute;
        public List<String> dns = new ArrayList<>();
        /** off | opportunistic | hostname | unknown */
        public String privateDnsMode;
        public String privateDnsHost;
        public String proxy;
    }

    public static String network(NetworkFacts n) {
        StringBuilder sb = new StringBuilder();
        sb.append("active: ").append(n.activeInterface == null ? "none" : n.activeInterface).append(" (")
                .append(orUnknown(n.activeTransport)).append("), validated: ").append(yesNo(n.validated)).append('\n');
        sb.append("defaultRoute: ").append(n.defaultRoute == null ? "none" : n.defaultRoute).append('\n');
        sb.append("dns: ").append(n.dns.isEmpty() ? "none" : join(n.dns)).append('\n');
        sb.append("privateDns: ").append(orUnknown(n.privateDnsMode));
        if (n.privateDnsHost != null && !n.privateDnsHost.isEmpty()) {
            sb.append(" ").append(n.privateDnsHost);
        }
        sb.append('\n');
        sb.append("proxy: ").append(n.proxy == null || n.proxy.isEmpty() ? "none" : n.proxy).append('\n');
        sb.append("interfaces:\n");
        for (InterfaceFacts i : n.interfaces) {
            sb.append("  ").append(i.name).append(i.up ? " up" : " down").append(" mtu ").append(i.mtu).append(' ')
                    .append(i.addresses.isEmpty() ? "-" : join(i.addresses)).append('\n');
        }
        return sb.toString();
    }

    static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(s);
        }
        return sb.toString();
    }

    // ---- permissions

    public static final String GRANTED = "granted";
    public static final String DENIED = "denied";
    public static final String NOT_DECLARED = "not declared";
    public static final String ALLOWED = "allowed";
    public static final String IGNORED = "ignored";
    public static final String DEFAULT = "default";
    public static final String UNKNOWN = "unknown";

    public static final class PermissionFact {
        public final String who;
        public final String name;
        /** One of the constants above. */
        public final String state;

        public PermissionFact(String who, String name, String state) {
            this.who = who;
            this.name = name;
            this.state = state;
        }
    }

    public static String permissions(List<PermissionFact> facts) {
        StringBuilder sb = new StringBuilder();
        String who = null;
        for (PermissionFact f : facts) {
            if (!f.who.equals(who)) {
                who = f.who;
                sb.append(who).append(":\n");
            }
            sb.append("  ").append(f.name).append(": ").append(f.state).append('\n');
        }
        return sb.toString();
    }
}
