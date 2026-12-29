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
package com.hmdm.launcher.impressbox.events;

/**
 * Decides when a new device boot has begun, so launcher.boot is sent once per boot (docs/launcher-events.json).
 *
 * The launcher keeps a small marker file. At every look (process start, configuration sync) it compares the marker
 * with the facts of now:
 * 1. both have a boot count (Settings.Global.BOOT_COUNT): different = new boot, equal = same boot;
 * 2. no count: uptime (elapsedRealtime) smaller than at the last look = new boot (works with a wrong clock);
 * 3. no count and the clock was valid both times: the boot epoch (wall clock minus uptime) moved more than
 *    {@link #EPOCH_TOLERANCE_MS} = new boot. A clock that was not set yet (no battery clock) never counts.
 * Pure Java; the Android glue reads the facts and the file.
 */
public final class BootTracker {

    public static final long EPOCH_TOLERANCE_MS = 60_000;

    private BootTracker() {
    }

    /** What the device says now. bootCount -1 when the ROM has none. */
    public static final class Facts {
        public final long bootCount;
        public final long elapsedMs;
        public final long wallMs;
        public final String versionName;

        public Facts(long bootCount, long elapsedMs, long wallMs, String versionName) {
            this.bootCount = bootCount;
            this.elapsedMs = elapsedMs;
            this.wallMs = wallMs;
            this.versionName = versionName == null ? "" : versionName;
        }
    }

    /** What the launcher wrote at its last look. */
    public static final class Marker {
        public final long bootCount;
        public final long lastElapsedMs;
        public final long lastWallMs;
        public final boolean lastWallValid;
        public final long bootEpochMs;
        public final boolean epochValid;
        public final String versionName;
        /** The boot event of the boot this marker describes has been queued. */
        public final boolean reported;
        /** Kept until the event is sent: the version before the update, "" when none. */
        public final String previousVersion;
        /** Kept until the event is sent: the last look before this boot, 0 when unknown. */
        public final long lastSeenTs;

        public Marker(long bootCount, long lastElapsedMs, long lastWallMs, boolean lastWallValid, long bootEpochMs,
                      boolean epochValid, String versionName, boolean reported, String previousVersion,
                      long lastSeenTs) {
            this.bootCount = bootCount;
            this.lastElapsedMs = lastElapsedMs;
            this.lastWallMs = lastWallMs;
            this.lastWallValid = lastWallValid;
            this.bootEpochMs = bootEpochMs;
            this.epochValid = epochValid;
            this.versionName = versionName == null ? "" : versionName;
            this.reported = reported;
            this.previousVersion = previousVersion == null ? "" : previousVersion;
            this.lastSeenTs = lastSeenTs;
        }

        /** One "key=value" line each. Version names hold no line ends; they are cut at the first one. */
        public String serialize() {
            return "v=1\nbootCount=" + bootCount + "\nlastElapsedMs=" + lastElapsedMs + "\nlastWallMs=" + lastWallMs
                    + "\nlastWallValid=" + lastWallValid + "\nbootEpochMs=" + bootEpochMs + "\nepochValid=" + epochValid
                    + "\nversionName=" + oneLine(versionName) + "\nreported=" + reported + "\npreviousVersion="
                    + oneLine(previousVersion) + "\nlastSeenTs=" + lastSeenTs + "\n";
        }

        /** The marker of a file text, or null when the text is empty or damaged (then the next look is a new boot). */
        public static Marker parse(String text) {
            if (text == null || text.isEmpty()) {
                return null;
            }
            try {
                long bootCount = Long.MIN_VALUE, lastElapsed = Long.MIN_VALUE, lastWall = Long.MIN_VALUE,
                        epoch = Long.MIN_VALUE, lastSeen = 0;
                boolean wallValid = false, epochValid = false, reported = false, version1 = false;
                String versionName = "", previous = "";
                for (String line : text.split("\n")) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String k = line.substring(0, eq);
                    String v = line.substring(eq + 1);
                    switch (k) {
                        case "v": version1 = "1".equals(v); break;
                        case "bootCount": bootCount = Long.parseLong(v); break;
                        case "lastElapsedMs": lastElapsed = Long.parseLong(v); break;
                        case "lastWallMs": lastWall = Long.parseLong(v); break;
                        case "lastWallValid": wallValid = Boolean.parseBoolean(v); break;
                        case "bootEpochMs": epoch = Long.parseLong(v); break;
                        case "epochValid": epochValid = Boolean.parseBoolean(v); break;
                        case "versionName": versionName = v; break;
                        case "reported": reported = Boolean.parseBoolean(v); break;
                        case "previousVersion": previous = v; break;
                        case "lastSeenTs": lastSeen = Long.parseLong(v); break;
                        default: break;
                    }
                }
                if (!version1 || bootCount == Long.MIN_VALUE || lastElapsed == Long.MIN_VALUE
                        || lastWall == Long.MIN_VALUE || epoch == Long.MIN_VALUE) {
                    return null;
                }
                return new Marker(bootCount, lastElapsed, lastWall, wallValid, epoch, epochValid, versionName,
                        reported, previous, lastSeen);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private static String oneLine(String s) {
            int n = s.indexOf('\n');
            String t = n >= 0 ? s.substring(0, n) : s;
            int r = t.indexOf('\r');
            return r >= 0 ? t.substring(0, r) : t;
        }
    }

    /** The outcome of one look. {@code marker} is what to write; {@code emit} says to queue launcher.boot now. */
    public static final class Result {
        public final Marker marker;
        public final boolean newBoot;
        public final boolean emit;
        /** Only when emit: the version before an update (null when none or unchanged). */
        public final String previousVersion;
        /** Only when emit: the last look before this boot (null when unknown). */
        public final Long lastSeenTs;
        /** Only when emit: the boot epoch (null when the clock was not set yet). */
        public final Long bootEpochMs;

        Result(Marker marker, boolean newBoot, boolean emit, String previousVersion, Long lastSeenTs,
               Long bootEpochMs) {
            this.marker = marker;
            this.newBoot = newBoot;
            this.emit = emit;
            this.previousVersion = previousVersion;
            this.lastSeenTs = lastSeenTs;
            this.bootEpochMs = bootEpochMs;
        }
    }

    /**
     * @param stored       the marker of the last look, null when there is none or it is damaged
     * @param now          the facts now
     * @param minValidWall wall clock times below this (the build time of the system image) mean "not set yet"
     * @param numberKnown  the device number is known: the event is queued only then, and stays pending until it is
     */
    public static Result decide(Marker stored, Facts now, long minValidWall, boolean numberKnown) {
        boolean wallValid = now.wallMs >= minValidWall;
        boolean newBoot = stored == null || isNewBoot(stored, now, wallValid);
        long epoch = now.wallMs - now.elapsedMs;
        Marker m;
        if (newBoot) {
            String previous = stored != null && !stored.versionName.isEmpty()
                    && !stored.versionName.equals(now.versionName) ? stored.versionName : "";
            long lastSeen = stored != null && stored.lastWallValid ? stored.lastWallMs : 0;
            m = new Marker(now.bootCount, now.elapsedMs, now.wallMs, wallValid, epoch, wallValid, now.versionName,
                    false, previous, lastSeen);
        } else {
            // same boot: keep the epoch of the first valid look; a clock set later gives the first valid epoch
            boolean keepEpoch = stored.epochValid || !wallValid;
            m = new Marker(stored.bootCount >= 0 ? stored.bootCount : now.bootCount, now.elapsedMs, now.wallMs,
                    wallValid, keepEpoch ? stored.bootEpochMs : epoch, stored.epochValid || wallValid,
                    now.versionName.isEmpty() ? stored.versionName : now.versionName, stored.reported,
                    stored.previousVersion, stored.lastSeenTs);
        }
        boolean emit = !m.reported && numberKnown;
        if (!emit) {
            return new Result(m, newBoot, false, null, null, null);
        }
        Marker done = new Marker(m.bootCount, m.lastElapsedMs, m.lastWallMs, m.lastWallValid, m.bootEpochMs,
                m.epochValid, m.versionName, true, "", 0);
        return new Result(done, newBoot, true, m.previousVersion.isEmpty() ? null : m.previousVersion,
                m.lastSeenTs > 0 ? m.lastSeenTs : null, m.epochValid ? m.bootEpochMs : null);
    }

    private static boolean isNewBoot(Marker s, Facts now, boolean wallValid) {
        if (s.bootCount >= 0 && now.bootCount >= 0) {
            return s.bootCount != now.bootCount;
        }
        if (now.elapsedMs < s.lastElapsedMs) {
            return true;
        }
        return s.epochValid && wallValid
                && Math.abs((now.wallMs - now.elapsedMs) - s.bootEpochMs) > EPOCH_TOLERANCE_MS;
    }
}
