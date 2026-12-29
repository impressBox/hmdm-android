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
package com.hmdm.launcher.impressbox.safemode;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * impressBox: decides whether this start of the main process runs our modules (docs/launcher-events.md, safe mode).
 * Pure Java; {@link SafeMode} connects it to the app.
 *
 * Only an uncaught Java exception counts, and only within {@link #STABLE_MS} of the start (or of a retry) of our
 * modules. A process that just ends (restart, update, reboot, power cut, kill) changes nothing. After {@link #LIMIT}
 * such crashes without a stable run in between the mode is SAFE; after {@link #LIMIT} more in SAFE it is BARE.
 * A new version code starts from zero. The time already waited for a retry is kept across restarts, so a box that is
 * switched on for a few hours a day gets its retry too.
 *
 * No method throws. A state file that cannot be read means NORMAL.
 */
public final class SafeModeGuard {

    public enum Mode { NORMAL, SAFE, BARE }

    /** Every module of ours has had its first run by then (the slowest, first aid, after 90 s). */
    public static final long STABLE_MS = 2 * 60_000L;
    static final int LIMIT = 3;
    /**
     * Time spent in SAFE or BARE before normal mode is tried again, by the number of retries that crashed. The longest
     * stays well under a day, so a box that restarts every night still gets its retry.
     */
    private static final long[] RETRY_MS = {30 * 60_000L, 2 * 3_600_000L, 6 * 3_600_000L};
    /** How often the waited time is saved; a restart loses at most this much. */
    static final long SAVE_WAIT_MS = 5 * 60_000L;
    private static final int MAX_COUNT = 1000;

    private final File file;
    private final long versionCode;
    private int crashes;
    private int safeCrashes;
    private int failedRetries;
    private long waitedMs;
    private long countedToMs;
    private Mode mode;
    private long windowStartMs;
    private boolean crashed;
    private boolean retrying;

    public SafeModeGuard(File file, long versionCode, long nowMs) {
        this.file = file;
        this.versionCode = versionCode;
        this.windowStartMs = nowMs;
        this.countedToMs = nowMs;
        load();
        mode = crashes < LIMIT ? Mode.NORMAL : safeCrashes < LIMIT ? Mode.SAFE : Mode.BARE;
    }

    public synchronized Mode mode() {
        return mode;
    }

    public synchronized int crashes() {
        return crashes;
    }

    public synchronized int failedRetries() {
        return failedRetries;
    }

    /**
     * How long this process has to stay in SAFE or BARE before {@link #retry}; -1 in NORMAL. What earlier processes
     * waited is taken off, but never to less than {@link #STABLE_MS}.
     */
    public synchronized long retryDelayMs() {
        return mode == Mode.NORMAL ? -1
                : Math.max(STABLE_MS, RETRY_MS[Math.min(failedRetries, RETRY_MS.length - 1)] - waitedMs);
    }

    /**
     * Saves the time waited in SAFE or BARE; call every {@link #SAVE_WAIT_MS}. Times are since boot, so changes of the
     * clock do not matter.
     */
    public synchronized void waited(long nowMs) {
        if (mode == Mode.NORMAL) {
            return;
        }
        waitedMs = Math.min(waitedMs + Math.max(0, nowMs - countedToMs), RETRY_MS[RETRY_MS.length - 1]);
        countedToMs = nowMs;
        save();
    }

    /**
     * True on a start where upstream's CrashLoopProtection should be cleared: the faults it holds were counted with
     * modules that are now off, and its launcher choice dialog would keep the box from syncing. True on the first
     * start in SAFE (and after a stable one) and on the first in BARE only, so it cannot keep a crash loop going.
     */
    public synchronized boolean clearLaunchFaults() {
        return (mode == Mode.SAFE && safeCrashes == 0) || (mode == Mode.BARE && safeCrashes == LIMIT);
    }

    /** An uncaught exception is ending the process. Counted at most once per process. */
    public synchronized void crash(long nowMs) {
        if (crashed || nowMs - windowStartMs >= STABLE_MS) {
            return;
        }
        crashed = true;
        if (mode == Mode.NORMAL) {
            waitedMs = 0;
            crashes = Math.min(crashes + 1, MAX_COUNT);
            if (retrying) {
                failedRetries = Math.min(failedRetries + 1, MAX_COUNT);
            }
        } else {
            safeCrashes = Math.min(safeCrashes + 1, MAX_COUNT);
        }
        save();
    }

    /** Our modules start again in this process: a crash within {@link #STABLE_MS} from now fails the retry. */
    public synchronized void retry(long nowMs) {
        mode = Mode.NORMAL;
        retrying = true;
        crashed = false;
        windowStartMs = nowMs;
        // a retry that is cut off (power, native crash) waits again, so it cannot repeat at every start
        waitedMs = 0;
        save();
    }

    /** Called {@link #STABLE_MS} after the start or a retry. True when a retry survived: safe mode is over. */
    public synchronized boolean stable() {
        if (crashed) {
            return false;
        }
        if (mode == Mode.SAFE && safeCrashes != 0) {
            safeCrashes = 0;
            save();
        }
        if (mode != Mode.NORMAL) {
            return false;
        }
        boolean recovered = retrying;
        retrying = false;
        if (crashes != 0 || safeCrashes != 0 || failedRetries != 0 || waitedMs != 0) {
            crashes = 0;
            safeCrashes = 0;
            failedRetries = 0;
            waitedMs = 0;
            save();
        }
        return recovered;
    }

    // one line: versionCode crashes safeCrashes failedRetries waitedMs
    private void load() {
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String[] p = in.readLine().trim().split(" ");
            if (Long.parseLong(p[0]) == versionCode) {
                int c = Integer.parseInt(p[1]);
                int s = Integer.parseInt(p[2]);
                int f = Integer.parseInt(p[3]);
                long w = Long.parseLong(p[4]);
                crashes = c;
                safeCrashes = s;
                failedRetries = Math.max(0, f);
                waitedMs = Math.max(0, w);
            }
        } catch (IOException | RuntimeException e) {
            // no file, unreadable or damaged: a normal start
        }
    }

    private void save() {
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write((versionCode + " " + crashes + " " + safeCrashes + " " + failedRetries + " " + waitedMs
                        + "\n")
                        .getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                tmp.delete();
            }
        } catch (IOException | RuntimeException e) {
            // not counted
        }
    }
}
