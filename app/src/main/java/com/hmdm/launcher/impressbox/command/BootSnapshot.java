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

/**
 * What the device says about its boot at one moment: boot count (-1 when the ROM has none), milliseconds since boot
 * (SystemClock.elapsedRealtime, -1 when unknown), wall clock, and the boot reason (null when not readable).
 * Taken before a reboot it is the marker the launcher owns, so the reboot is confirmed without BOOT_COUNT.
 */
public final class BootSnapshot {

    /** The boot epoch (wall - elapsed) moves this much between two reads inside one boot at most (clock steps aside). */
    static final long EPOCH_TOLERANCE_MS = 30_000;

    public final long bootCount;
    public final long elapsedMs;
    public final long wallMs;
    public final String bootReason;

    public BootSnapshot(long bootCount, long elapsedMs, long wallMs, String bootReason) {
        this.bootCount = bootCount;
        this.elapsedMs = elapsedMs;
        this.wallMs = wallMs;
        this.bootReason = bootReason;
    }

    public static BootSnapshot countOnly(long bootCount) {
        return new BootSnapshot(bootCount, -1, -1, null);
    }

    public boolean hasClock() {
        return elapsedMs >= 0 && wallMs > 0;
    }

    public long bootEpochMs() {
        return wallMs - elapsedMs;
    }

    /**
     * How the new boot was seen, or null when this is still the same boot as the marker. When the boot count is known
     * on both sides it alone decides (a wall-clock step inside one boot, e.g. a first NTP sync, is not a boot). Only when a
     * count is missing: uptime smaller than at the marker, then boot epoch moved.
     */
    public static String confirmedBy(long anchorBootCount, long markerElapsedMs, long markerWallMs, BootSnapshot now) {
        if (anchorBootCount >= 0 && now.bootCount >= 0) {
            return now.bootCount > anchorBootCount ? "bootCount" : null;
        }
        if (markerElapsedMs < 0 || markerWallMs <= 0 || !now.hasClock()) {
            return null;
        }
        if (now.elapsedMs < markerElapsedMs) {
            return "uptime";
        }
        if (Math.abs(now.bootEpochMs() - (markerWallMs - markerElapsedMs)) > EPOCH_TOLERANCE_MS) {
            return "bootEpoch";
        }
        return null;
    }
}
