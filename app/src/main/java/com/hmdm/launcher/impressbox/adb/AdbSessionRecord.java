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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The open ADB session as it is kept on disk, so a launcher restart keeps it until expiry. It also carries the boot
 * marker of the moment it was opened (boot count, uptime, wall clock), so a device boot ends it. The end is judged by the
 * wall clock and, inside the same boot, by uptime too (a stepped clock cannot make a session longer than asked).
 */
public final class AdbSessionRecord {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The command that opened the session. */
    public final String cmdId;
    /** Who opened it. */
    public final String actor;
    public final long openedAtMs;
    public final long expiresAtMs;
    /** Uptime (SystemClock.elapsedRealtime) at which the session ends, same boot only. */
    public final long expiresElapsedMs;
    /** The command that set the current expiry (opened or prolonged). */
    public final String lastCmdId;
    public final long bootCount;
    public final long markerElapsedMs;
    public final long markerWallMs;

    public AdbSessionRecord(String cmdId, String actor, long openedAtMs, long expiresAtMs, long expiresElapsedMs,
                            String lastCmdId, long bootCount, long markerElapsedMs, long markerWallMs) {
        this.cmdId = cmdId;
        this.actor = actor;
        this.openedAtMs = openedAtMs;
        this.expiresAtMs = expiresAtMs;
        this.expiresElapsedMs = expiresElapsedMs;
        this.lastCmdId = lastCmdId;
        this.bootCount = bootCount;
        this.markerElapsedMs = markerElapsedMs;
        this.markerWallMs = markerWallMs;
    }

    /** Same session, new expiry (one session per device: a new command moves the expiry). */
    public AdbSessionRecord prolonged(String byCmdId, long newExpiresAtMs, long newExpiresElapsedMs) {
        return new AdbSessionRecord(cmdId, actor, openedAtMs, newExpiresAtMs, newExpiresElapsedMs, byCmdId, bootCount,
                markerElapsedMs, markerWallMs);
    }

    /** True when wall clock or uptime says the end has come. Uptime is only used when {@code sameBoot}. */
    public boolean expired(long nowMs, long elapsedNowMs, boolean sameBoot) {
        if (nowMs >= expiresAtMs) {
            return true;
        }
        return sameBoot && expiresElapsedMs > 0 && elapsedNowMs >= expiresElapsedMs;
    }

    String toJson() {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("v", 1);
        n.put("cmdId", cmdId);
        n.put("actor", actor);
        n.put("openedAtMs", openedAtMs);
        n.put("expiresAtMs", expiresAtMs);
        n.put("expiresElapsedMs", expiresElapsedMs);
        n.put("lastCmdId", lastCmdId);
        n.put("bootCount", bootCount);
        n.put("markerElapsedMs", markerElapsedMs);
        n.put("markerWallMs", markerWallMs);
        return n.toString();
    }

    /** Null when the text is not a usable record. */
    static AdbSessionRecord fromJson(String text) {
        try {
            JsonNode n = MAPPER.readTree(text);
            if (n == null || !n.isObject() || !n.path("expiresAtMs").isNumber() || !n.path("cmdId").isTextual()) {
                return null;
            }
            return new AdbSessionRecord(n.path("cmdId").asText(), n.path("actor").asText(""),
                    n.path("openedAtMs").asLong(0), n.path("expiresAtMs").asLong(0),
                    n.path("expiresElapsedMs").asLong(-1), n.path("lastCmdId").asText(n.path("cmdId").asText()),
                    n.path("bootCount").asLong(-1), n.path("markerElapsedMs").asLong(-1),
                    n.path("markerWallMs").asLong(0));
        } catch (Exception e) {
            return null;
        }
    }
}
