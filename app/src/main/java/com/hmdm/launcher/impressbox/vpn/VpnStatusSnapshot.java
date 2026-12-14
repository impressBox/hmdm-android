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

package com.hmdm.launcher.impressbox.vpn;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;

import com.hmdm.launcher.util.LegacyUtils;
import com.hmdm.launcher.util.Utils;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Read-only VPN status for the status heartbeat (launcher.status, field "vpn", docs/launcher-events.json):
 * {@link #current(Context)} then {@link #toMap()}. Reads only files and the device policy manager, so it can be
 * called from any thread and from the main process without touching the ":vpn" process. The keeper refreshes the
 * tunnel's status file every minute, so the data is at most about a minute old.
 *
 * state: "up" | "down" | "connecting" | "notEnrolled".
 */
public final class VpnStatusSnapshot {

    public static final String UP = "up";
    public static final String DOWN = "down";
    public static final String CONNECTING = "connecting";
    public static final String NOT_ENROLLED = "notEnrolled";

    // Set by VpnKeeper each time it decides whether the VPN is wanted
    private static volatile boolean wanted;

    public final boolean enabled;
    public final String state;
    /** Tunnel address without the prefix length; null before enrolment. */
    public final String address;
    /** Seconds from the last handshake to the time the tunnel wrote its status; null when there never was one. */
    public final Long handshakeAgeSec;
    public final boolean alwaysOn;

    VpnStatusSnapshot(boolean enabled, String state, String address, Long handshakeAgeSec, boolean alwaysOn) {
        this.enabled = enabled;
        this.state = state;
        this.address = address;
        this.handshakeAgeSec = handshakeAgeSec;
        this.alwaysOn = alwaysOn;
    }

    static boolean isWanted() {
        return wanted;
    }

    static void noteWanted(boolean value) {
        wanted = value;
    }

    /** Pure: the snapshot from the raw facts. */
    public static VpnStatusSnapshot compute(long nowMs, boolean wanted, boolean configured, String address,
                                            boolean statusPresent, long statusTimeMs, String tunnelState,
                                            String error, long handshakeMs, boolean alwaysOn) {
        String addr = address == null || address.trim().isEmpty() ? null : address.trim().replaceFirst("/\\d+$", "");
        String state;
        Long age = null;
        if (!wanted) {
            state = DOWN;
        } else if (!configured) {
            state = NOT_ENROLLED;
        } else if (!statusPresent) {
            state = CONNECTING;
        } else if ("UP".equals(tunnelState) && error == null && nowMs - statusTimeMs <= VpnEventRules.STATUS_STALE_MS) {
            state = UP;
        } else {
            state = DOWN;
        }
        if (configured && statusPresent && handshakeMs > 0) {
            age = Long.valueOf(Math.max(0, (statusTimeMs - handshakeMs) / 1000));
        }
        return new VpnStatusSnapshot(wanted, state, addr, age, alwaysOn);
    }

    /** The "vpn" object of launcher.status. */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", enabled);
        m.put("state", state);
        if (address != null) {
            m.put("address", address);
        }
        if (handshakeAgeSec != null) {
            m.put("handshakeAgeSec", handshakeAgeSec);
        }
        m.put("alwaysOn", alwaysOn);
        return m;
    }

    /** Reads the files and the policy now. Never throws. */
    public static VpnStatusSnapshot current(Context context) {
        try {
            JSONObject status = VpnFiles.readStatus(context);
            String config = VpnFiles.readConfig(context);
            boolean configured = config != null;
            String address = addressOf(config);
            boolean statusPresent = status != null;
            return compute(System.currentTimeMillis(), wanted, configured, address, statusPresent,
                    statusPresent ? status.optLong("time", 0) : 0, statusPresent ? status.optString("state") : null,
                    statusPresent && status.has("error") ? status.optString("error") : null,
                    statusPresent ? status.optLong("handshake", 0) : 0, isAlwaysOnHeld(context));
        } catch (RuntimeException e) {
            return new VpnStatusSnapshot(false, DOWN, null, null, false);
        }
    }

    /** The "Address = ..." value of wg.conf (enrolled or set by hand); null when there is none. */
    static String addressOf(String config) {
        if (config == null) {
            return null;
        }
        for (String line : config.split("\\r?\\n")) {
            String t = line.trim();
            if (t.regionMatches(true, 0, "Address", 0, 7)) {
                int eq = t.indexOf('=');
                if (eq > 0 && t.substring(7, eq).trim().isEmpty()) {
                    return t.substring(eq + 1).trim();
                }
            }
        }
        return null;
    }

    /** True when this app is the system's always-on VPN package (device owner only). */
    static boolean isAlwaysOnHeld(Context context) {
        try {
            if (!Utils.isDeviceOwner(context)) {
                return false;
            }
            DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName admin = LegacyUtils.getAdminComponentName(context);
            return context.getPackageName().equals(dpm.getAlwaysOnVpnPackage(admin));
        } catch (RuntimeException e) {
            return false;
        }
    }
}
