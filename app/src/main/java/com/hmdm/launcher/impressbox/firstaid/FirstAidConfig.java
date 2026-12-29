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

package com.hmdm.launcher.impressbox.firstaid;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * What the configuration says about first aid. The caps are compiled in (PLAN D6); only the two waiting times and
 * the allowed foreground packages come from the configuration, within hard bounds.
 */
public final class FirstAidConfig {

    /** At most this many actions (start or restart) in any 60 minutes, then stop and report. */
    public static final int CAP_PER_HOUR = 3;
    public static final long HOUR_MS = 3_600_000L;
    /** Least time between two actions: the player's own safe mode counts quick restarts (same number as PlayerStartLog). */
    public static final long MIN_BETWEEN_ACTIONS_MS = 120_000L;

    public static final int START_AFTER_DEFAULT_SECONDS = 60;
    public static final int START_AFTER_MIN_SECONDS = 30;
    public static final int START_AFTER_MAX_SECONDS = 600;
    public static final int HEALTH_SILENT_DEFAULT_MINUTES = 5;
    public static final int HEALTH_SILENT_MIN_MINUTES = 2;
    public static final int HEALTH_SILENT_MAX_MINUTES = 60;

    public final FirstAidMode mode;
    /** Reflex 1: the player is gone or not in front for this long. */
    public final long startAfterMs;
    /** Reflex 2: the health port has been silent for this long. */
    public final long healthSilentMs;
    /** The configuration expects a player (kiosk mode or a main app). Without it first aid does nothing. */
    public final boolean playerExpected;
    /** Packages that may be in front instead of the player (Hikvision WonderCast and the like). */
    public final Set<String> allowedForeground;
    /** Also start a dead player where the configuration has kiosk mode off. Default false. */
    public final boolean withoutKiosk;

    public FirstAidConfig(FirstAidMode mode, long startAfterMs, long healthSilentMs, boolean playerExpected,
                          Set<String> allowedForeground) {
        this(mode, startAfterMs, healthSilentMs, playerExpected, allowedForeground, false);
    }

    public FirstAidConfig(FirstAidMode mode, long startAfterMs, long healthSilentMs, boolean playerExpected,
                          Set<String> allowedForeground, boolean withoutKiosk) {
        this.withoutKiosk = withoutKiosk;
        this.mode = mode == null ? FirstAidMode.OFF : mode;
        this.startAfterMs = startAfterMs;
        this.healthSilentMs = healthSilentMs;
        this.playerExpected = playerExpected;
        this.allowedForeground = allowedForeground == null ? Collections.<String>emptySet() : allowedForeground;
    }

    /** From the raw setting texts; unreadable, missing or out of bounds values fall back to the defaults. */
    public static FirstAidConfig fromSettings(String mode, String startAfterSeconds, String healthSilentMinutes,
                                              String allowedForegroundCsv, boolean playerExpected) {
        return fromSettings(mode, startAfterSeconds, healthSilentMinutes, allowedForegroundCsv, playerExpected, null);
    }

    /** {@code withoutKiosk}: only the word "start" turns it on, anything else leaves it off. */
    public static FirstAidConfig fromSettings(String mode, String startAfterSeconds, String healthSilentMinutes,
                                              String allowedForegroundCsv, boolean playerExpected, String withoutKiosk) {
        int n = clamp(parseInt(startAfterSeconds, START_AFTER_DEFAULT_SECONDS), START_AFTER_MIN_SECONDS,
                START_AFTER_MAX_SECONDS);
        int m = clamp(parseInt(healthSilentMinutes, HEALTH_SILENT_DEFAULT_MINUTES), HEALTH_SILENT_MIN_MINUTES,
                HEALTH_SILENT_MAX_MINUTES);
        Set<String> allowed = new HashSet<>();
        if (allowedForegroundCsv != null) {
            for (String p : allowedForegroundCsv.split("[,;\\s]+")) {
                if (!p.isEmpty()) {
                    allowed.add(p);
                }
            }
        }
        return new FirstAidConfig(FirstAidMode.parse(mode), n * 1000L, m * 60_000L, playerExpected, allowed,
                withoutKiosk != null && "start".equalsIgnoreCase(withoutKiosk.trim()));
    }

    private static int parseInt(String s, int fallback) {
        try {
            return s == null ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
