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

import com.hmdm.launcher.impressbox.events.BuiltDocument;
import com.hmdm.launcher.impressbox.events.EventDocuments;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Builds the launcher.status payload and message from a {@link StatusSnapshot}. Pure; field names are those of docs/launcher-events.json. */
public final class StatusPayload {

    public static final String TYPE = "launcher.status";

    private StatusPayload() {
    }

    /** The finished launcher.status document (severity info). */
    public static BuiltDocument document(EventDocuments documents, StatusSnapshot s) {
        return documents.event(TYPE, EventDocuments.SEVERITY_INFO, message(s), build(s));
    }

    /** The payload map ("v" is added by EventDocuments). Unknown (null) values are left out; nested objects are left out when empty. */
    public static Map<String, Object> build(StatusSnapshot s) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("uptimeMs", s.uptimeMs);
        put(p, "bootCount", s.bootCount);
        put(p, "bootEpoch", s.bootEpoch);
        p.put("deviceOwner", s.deviceOwner);
        put(p, "deviceIdSource", s.deviceIdSource);
        put(p, "level", s.level);
        put(p, "permissions", s.permissions);
        put(p, "vendorAdapters", s.vendorAdapters);
        put(p, "homePackage", s.homePackage);
        put(p, "foregroundPackage", s.foregroundPackage);
        put(p, "kiosk", s.kiosk);
        if (s.player != null) {
            StatusSnapshot.Player x = s.player;
            Map<String, Object> m = new LinkedHashMap<>();
            put(m, "pkg", x.pkg);
            m.put("installed", x.installed);
            m.put("enabled", x.enabled);
            put(m, "version", x.version);
            put(m, "running", x.running);
            p.put("player", m);
        }
        if (s.vpn != null) {
            StatusSnapshot.Vpn x = s.vpn;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("enabled", x.enabled);
            put(m, "state", x.state);
            put(m, "address", x.address);
            put(m, "handshakeAgeSec", x.handshakeAgeSec);
            put(m, "alwaysOn", x.alwaysOn);
            p.put("vpn", m);
        }
        if (s.adb != null) {
            StatusSnapshot.Adb x = s.adb;
            Map<String, Object> m = new LinkedHashMap<>();
            put(m, "adbMode", x.adbMode);
            m.put("adbEnabled", x.adbEnabled);
            m.put("tcpPort", x.tcpPort);
            put(m, "wirelessDebugging", x.wirelessDebugging);
            m.put("sessionOpen", x.sessionOpen);
            put(m, "expiresAt", x.expiresAt);
            p.put("adb", m);
        }
        if (s.storage != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("freeBytes", s.storage.freeBytes);
            m.put("totalBytes", s.storage.totalBytes);
            p.put("storage", m);
        }
        if (s.memory != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("availBytes", s.memory.availBytes);
            m.put("totalBytes", s.memory.totalBytes);
            m.put("low", s.memory.low);
            p.put("memory", m);
        }
        if (s.network != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            put(m, "type", s.network.type);
            m.put("validated", s.network.validated);
            p.put("network", m);
        }
        if (s.mdm != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            put(m, "lastSyncAgeSec", s.mdm.lastSyncAgeSec);
            m.put("failuresInRow", s.mdm.failuresInRow);
            p.put("mdm", m);
        }
        if (s.firstAid != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            put(m, "mode", s.firstAid.mode);
            m.put("restartsLastHour", s.firstAid.restartsLastHour);
            p.put("firstAid", m);
        }
        if (s.queue != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pending", s.queue.pending);
            put(m, "droppedSinceBoot", s.queue.droppedSinceBoot);
            p.put("queue", m);
        }
        return p;
    }

    /** One line for people: "Status: player 2.1.21 running, VPN up (handshake 48 s), ADB off, 5.1 GB free". */
    public static String message(StatusSnapshot s) {
        StringBuilder b = new StringBuilder("Status: ");
        StatusSnapshot.Player pl = s.player;
        if (pl == null) {
            b.append("player unknown");
        } else if (!pl.installed) {
            b.append("player not installed");
        } else {
            b.append("player ");
            if (pl.version != null) {
                b.append(pl.version).append(' ');
            }
            b.append(!pl.enabled ? "disabled" : pl.running == null ? "enabled" : pl.running ? "running" : "not running");
        }
        b.append(", VPN ");
        StatusSnapshot.Vpn v = s.vpn;
        if (v == null) {
            b.append("unknown");
        } else if (!v.enabled) {
            b.append("off");
        } else {
            b.append(v.state == null ? "on" : v.state);
            if (v.handshakeAgeSec != null) {
                b.append(" (handshake ").append(v.handshakeAgeSec).append(" s)");
            }
        }
        b.append(", ADB ");
        if (s.adb == null) {
            b.append("unknown");
        } else {
            b.append(s.adb.adbEnabled ? (s.adb.tcpPort > 0 ? "on tcp " + s.adb.tcpPort : "on") : "off");
        }
        if (s.storage != null) {
            b.append(String.format(Locale.US, ", %.1f GB free", s.storage.freeBytes / 1073741824.0));
        }
        return b.toString();
    }

    private static void put(Map<String, Object> m, String key, Object value) {
        if (value != null) {
            m.put(key, value);
        }
    }
}
