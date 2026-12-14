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

/**
 * Turns what the VPN tunnel process writes to its status file (VpnFiles.readStatus: state UP/DOWN/TOGGLE, configured, handshake in
 * epoch ms, time of writing in epoch ms) into the "vpn" part of launcher.status. Pure.
 * TODO P2.1: VpnKeeper does not expose "connecting" or its own state; when P2.1 adds an API, read it here instead of the file.
 */
public final class VpnStatusMapper {

    /** The tunnel process rewrites the file every few seconds; a file older than this means the process is gone. */
    public static final long STALE_FILE_MS = 120_000;

    private VpnStatusMapper() {
    }

    /**
     * @param enrolled   the device has a tunnel address (hand-set or from the hub)
     * @param fileState  "state" of the status file, null when there is no file
     * @param configured "configured" of the status file
     * @param fileTimeMs "time" of the status file, 0 when unknown
     * @param handshakeMs latest WireGuard handshake (epoch ms), 0 when there never was one
     * @param nowMs      now (epoch ms)
     */
    public static StatusSnapshot.Vpn map(boolean enabled, boolean enrolled, String fileState, boolean configured,
                                         long fileTimeMs, long handshakeMs, long nowMs) {
        StatusSnapshot.Vpn v = new StatusSnapshot.Vpn();
        v.enabled = enabled;
        if (!enabled) {
            v.state = "down";
            return v;
        }
        if (!enrolled && !configured) {
            v.state = "notEnrolled";
            return v;
        }
        boolean fresh = fileState != null && fileTimeMs > 0 && nowMs - fileTimeMs <= STALE_FILE_MS;
        if (fresh && "UP".equals(fileState)) {
            v.state = "up";
            if (handshakeMs > 0 && handshakeMs <= nowMs) {
                v.handshakeAgeSec = (nowMs - handshakeMs) / 1000;
            }
        } else if (fileState == null && configured) {
            v.state = "connecting";
        } else {
            v.state = "down";
        }
        return v;
    }
}
