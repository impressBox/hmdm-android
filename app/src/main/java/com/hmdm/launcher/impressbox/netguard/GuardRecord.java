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

package com.hmdm.launcher.impressbox.netguard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The network change in flight, kept on disk BEFORE anything is applied, so a launcher crash or a reboot in the middle
 * leaves enough to put the old state back at the next start (dead-man restore). It never holds arguments of the
 * command (no passphrase): only the kind and the opaque restore state the change captured ("previous").
 */
public final class GuardRecord {

    /** Written, apply not finished (it may have happened, partly or fully). Restored at the next start. */
    public static final String PREPARED = "prepared";
    /** Applied, waiting for HMDM to answer. A restart inside the same boot and window resumes the wait. */
    public static final String VERIFYING = "verifying";
    /** The restore was tried and failed; tried again at every start, up to {@link NetworkGuard#MAX_RESTORE_ATTEMPTS}. */
    public static final String RESTORING = "restoring";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public final String cmdId;
    /** wifiAdd, setProxy, setPrivateDns (or ethernetSet later). */
    public final String kind;
    public final String phase;
    /** What the change needs to put the old state back: opaque to the guard, never a secret. */
    public final String previous;
    public final int verifySeconds;
    public final long startedWallMs;
    public final long deadlineWallMs;
    /** Uptime at which the window ends, same boot only. */
    public final long deadlineElapsedMs;
    public final long bootCount;
    public final long markerElapsedMs;
    public final long markerWallMs;
    public final int restoreAttempts;

    public GuardRecord(String cmdId, String kind, String phase, String previous, int verifySeconds, long startedWallMs,
                       long deadlineWallMs, long deadlineElapsedMs, long bootCount, long markerElapsedMs,
                       long markerWallMs, int restoreAttempts) {
        this.cmdId = cmdId;
        this.kind = kind;
        this.phase = phase;
        this.previous = previous;
        this.verifySeconds = verifySeconds;
        this.startedWallMs = startedWallMs;
        this.deadlineWallMs = deadlineWallMs;
        this.deadlineElapsedMs = deadlineElapsedMs;
        this.bootCount = bootCount;
        this.markerElapsedMs = markerElapsedMs;
        this.markerWallMs = markerWallMs;
        this.restoreAttempts = restoreAttempts;
    }

    public GuardRecord withPhase(String newPhase) {
        return new GuardRecord(cmdId, kind, newPhase, previous, verifySeconds, startedWallMs, deadlineWallMs,
                deadlineElapsedMs, bootCount, markerElapsedMs, markerWallMs, restoreAttempts);
    }

    /** The apply step found out more about what to restore (the id of the network it added, for example). */
    public GuardRecord withPrevious(String newPrevious) {
        return new GuardRecord(cmdId, kind, phase, newPrevious, verifySeconds, startedWallMs, deadlineWallMs,
                deadlineElapsedMs, bootCount, markerElapsedMs, markerWallMs, restoreAttempts);
    }

    public GuardRecord withRestoreAttempts(int attempts) {
        return new GuardRecord(cmdId, kind, RESTORING, previous, verifySeconds, startedWallMs, deadlineWallMs,
                deadlineElapsedMs, bootCount, markerElapsedMs, markerWallMs, attempts);
    }

    String toJson() {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("v", 1);
        n.put("cmdId", cmdId);
        n.put("kind", kind);
        n.put("phase", phase);
        n.put("previous", previous);
        n.put("verifySeconds", verifySeconds);
        n.put("startedWallMs", startedWallMs);
        n.put("deadlineWallMs", deadlineWallMs);
        n.put("deadlineElapsedMs", deadlineElapsedMs);
        n.put("bootCount", bootCount);
        n.put("markerElapsedMs", markerElapsedMs);
        n.put("markerWallMs", markerWallMs);
        n.put("restoreAttempts", restoreAttempts);
        return n.toString();
    }

    /** Null when the text is not a usable record. */
    static GuardRecord fromJson(String text) {
        try {
            JsonNode n = MAPPER.readTree(text);
            if (n == null || !n.isObject() || !n.path("cmdId").isTextual() || !n.path("kind").isTextual()) {
                return null;
            }
            String phase = n.path("phase").asText("");
            if (!PREPARED.equals(phase) && !VERIFYING.equals(phase) && !RESTORING.equals(phase)) {
                return null;
            }
            return new GuardRecord(n.path("cmdId").asText(), n.path("kind").asText(), phase,
                    n.path("previous").isTextual() ? n.path("previous").asText() : "",
                    n.path("verifySeconds").asInt(NetworkGuard.DEFAULT_VERIFY_SECONDS),
                    n.path("startedWallMs").asLong(0), n.path("deadlineWallMs").asLong(0),
                    n.path("deadlineElapsedMs").asLong(-1), n.path("bootCount").asLong(-1),
                    n.path("markerElapsedMs").asLong(-1), n.path("markerWallMs").asLong(0),
                    n.path("restoreAttempts").asInt(0));
        } catch (Exception e) {
            return null;
        }
    }
}
