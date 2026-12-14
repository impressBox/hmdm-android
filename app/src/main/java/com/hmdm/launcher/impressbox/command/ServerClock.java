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

import java.io.File;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * "Now" for the expiry check and the rate limits: the Date header of the latest accepted answer of the HMDM server,
 * carried forward with the monotonic clock, so a device with a wrong clock still judges iat and exp by server time.
 *
 * <p>Rules (all pure, the monotonic and the device clock are injected):
 * <ul>
 * <li>Every accepted Date replaces the anchor, so a monotonic clock that runs a little fast or slow is corrected at
 *     the next answer instead of piling up a drift.</li>
 * <li>The clock may be set back by at most {@link #MAX_SLEW_BACK_SECONDS} below the highest time it has reached (this
 *     boot's anchor, or the stored maximum after a restart). A Date further back is ignored. Seen command ids are
 *     therefore kept {@link #REPLAY_MARGIN_SECONDS} longer ({@link InMemorySeenIdStore}), so a slew cannot reopen
 *     the replay window of an id that was already forgotten.</li>
 * <li>A Date more than {@link #MAX_FORWARD_SECONDS} ahead of the running anchor is ignored, so one wrong answer of
 *     the server cannot park the clock in the future. The first Date of a boot has no anchor: it is held against the
 *     device clock and the stored maximum (see {@link #observeDateHeader}).</li>
 * <li>Without any Date the clock is the device clock, but never below the stored maximum carried forward with the
 *     monotonic clock, so a box without a battery clock that boots offline still moves on.</li>
 * </ul>
 *
 * <p>The highest time ever reached is kept in one or more small files (written when it has advanced by
 * {@link #PERSIST_STEP_SECONDS}, so a file may lag the true maximum by that much). Copies are read together and the
 * maximum wins; a missing copy is logged and written again.
 */
public final class ServerClock implements ServerTimeSource {

    /** 2020-01-01 and 2100-01-01 UTC: a Date outside these is not believed. */
    static final long MIN_SECONDS = 1577836800L;
    static final long MAX_SECONDS = 4102444800L;

    /** The file is rewritten when the maximum is this far past the stored value. */
    static final long PERSIST_STEP_SECONDS = 300;
    /** A device clock from 2026-01-01 on is taken as plausible. */
    static final long PLAUSIBLE_DEVICE_SECONDS = 1767225600L;
    /** The running anchor accepts a Date at most this far ahead of itself. */
    static final long MAX_FORWARD_SECONDS = 86400L;
    /** First Date of a boot, device clock plausible: at most this far ahead of the device clock or the stored time. */
    static final long MAX_FIRST_AHEAD_SECONDS = 7L * 86400L;
    /** First Date of a boot, device clock not plausible (no battery clock): this far past the stored time. */
    static final long MAX_FIRST_AHEAD_NO_CLOCK_SECONDS = 400L * 86400L;
    /** A Date may be this far below the highest time reached. */
    static final long MAX_SLEW_BACK_SECONDS = 600;
    /** Seen ids are kept this long beyond their expiry tolerance: the slew plus the lag of the stored maximum. */
    public static final long REPLAY_MARGIN_SECONDS = MAX_SLEW_BACK_SECONDS + PERSIST_STEP_SECONDS;

    private final LongSupplier monotonicMillis;
    private final LongSupplier deviceMillis;
    private Consumer<String> log = s -> { };
    private List<File> stateFiles = Collections.emptyList();
    private long persistedMax; // seconds, the highest value on disk (0 = none)
    private long persistedAtMonotonic;
    private long highWater; // seconds, the highest time this boot's anchor has reached
    private long serverMillisAtObservation = -1;
    private long monotonicAtObservation;
    private boolean warnedBack;
    private boolean warnedAhead;
    private boolean warnedWrite;

    public ServerClock(LongSupplier monotonicMillis, LongSupplier deviceMillis) {
        this.monotonicMillis = monotonicMillis;
        this.deviceMillis = deviceMillis;
    }

    /** One state file: see {@link #attach(List, Consumer, boolean)}. */
    public void attach(File file, Consumer<String> logger) {
        attach(Collections.singletonList(file), logger, false);
    }

    /**
     * Connects the clock to its state files and a log. Reads all copies and keeps the highest value; an anchor taken
     * from a header seen before this call that lies below it is dropped. A copy that is missing or damaged while
     * another one holds a value is logged and written again; when none holds a value on a device that is
     * {@code enrolled}, that is logged too. Calling it again with the same files changes nothing.
     */
    public synchronized void attach(List<File> files, Consumer<String> logger, boolean enrolled) {
        if (files.equals(stateFiles)) {
            return;
        }
        this.stateFiles = new ArrayList<>(files);
        if (logger != null) {
            this.log = logger;
        }
        long best = 0;
        int missing = 0;
        for (File f : stateFiles) {
            long v = readCopy(f);
            if (v == 0) {
                missing++;
            }
            best = Math.max(best, v);
        }
        if (best > persistedMax) {
            persistedMax = best;
            persistedAtMonotonic = monotonicMillis.getAsLong();
        }
        if (best > 0 && missing > 0) {
            log.accept("IBCMD replay state: a copy of the server clock was missing or damaged and is written again");
            writeCopies(best);
        } else if (best == 0 && enrolled && !stateFiles.isEmpty()) {
            log.accept("IBCMD replay state: the server clock is missing on an enrolled device");
        }
        if (serverMillisAtObservation >= 0) {
            highWater = Math.max(highWater, anchoredSeconds());
            if (anchoredSeconds() < persistedMax - MAX_SLEW_BACK_SECONDS) {
                serverMillisAtObservation = -1;
                warnBack("Date header before the stored server time ignored");
            }
        }
    }

    /**
     * Called with the Date header of an HMDM answer; a missing, unreadable, backward or far-ahead header changes
     * nothing. A Date may be up to {@link #MAX_SLEW_BACK_SECONDS} below the highest time reached; it is then taken
     * as it is (the clock is set back by the difference).
     */
    public synchronized void observeDateHeader(String header) {
        long seconds = parseHttpDate(header);
        if (seconds < 0) {
            return;
        }
        boolean anchored = serverMillisAtObservation >= 0;
        long reached = Math.max(persistedMax, anchored ? Math.max(highWater, anchoredSeconds()) : highWater);
        if (seconds < reached - MAX_SLEW_BACK_SECONDS) {
            warnBack("Date header earlier than the server time already seen ignored");
            return;
        }
        if (seconds > limitAhead(anchored)) {
            if (!warnedAhead) {
                warnedAhead = true;
                log.accept("IBCMD server Date header far ahead of the clock ignored");
            }
            return;
        }
        highWater = Math.max(reached, seconds);
        serverMillisAtObservation = seconds * 1000;
        monotonicAtObservation = monotonicMillis.getAsLong();
        persist(highWater);
    }

    /** The latest Date acceptable now; Long.MAX_VALUE when there is nothing to hold it against. */
    private long limitAhead(boolean anchored) {
        if (anchored) {
            return anchoredSeconds() + MAX_FORWARD_SECONDS;
        }
        long device = deviceMillis.getAsLong() / 1000;
        boolean plausible = device >= PLAUSIBLE_DEVICE_SECONDS;
        long stored = persistedMax > 0 ? carriedPersisted() : 0;
        if (plausible) {
            return Math.max(device, stored) + MAX_FIRST_AHEAD_SECONDS;
        }
        return stored > 0 ? stored + MAX_FIRST_AHEAD_NO_CLOCK_SECONDS : Long.MAX_VALUE;
    }

    public synchronized boolean hasServerTime() {
        return serverMillisAtObservation >= 0;
    }

    /** The highest server time on disk, seconds; 0 when none. For tests and status. */
    public synchronized long persistedMaxSeconds() {
        return persistedMax;
    }

    @Override
    public synchronized long nowSeconds() {
        if (serverMillisAtObservation < 0) {
            long carried = persistedMax > 0 ? carriedPersisted() : 0;
            return Math.max(deviceMillis.getAsLong() / 1000, carried);
        }
        return anchoredSeconds();
    }

    /** The stored maximum, moved on by the monotonic time since it was read or written. */
    private long carriedPersisted() {
        return persistedMax + Math.max(0, monotonicMillis.getAsLong() - persistedAtMonotonic) / 1000;
    }

    private long elapsed() {
        return Math.max(0, monotonicMillis.getAsLong() - monotonicAtObservation);
    }

    private long anchoredSeconds() {
        return (serverMillisAtObservation + elapsed()) / 1000;
    }

    private void persist(long seconds) {
        if (stateFiles.isEmpty() || seconds < persistedMax + PERSIST_STEP_SECONDS) {
            return;
        }
        if (writeCopies(seconds)) {
            persistedMax = seconds;
            persistedAtMonotonic = monotonicMillis.getAsLong();
        }
    }

    /** True when at least one copy holds the value. */
    private boolean writeCopies(long seconds) {
        boolean any = false;
        boolean all = true;
        for (File f : stateFiles) {
            if (StateFiles.writeAtomic(f, Long.toString(seconds) + "\n")) {
                any = true;
            } else {
                all = false;
            }
        }
        if (!all && !warnedWrite) {
            warnedWrite = true;
            log.accept(any ? "IBCMD server time could not be stored in every copy" : "IBCMD server time could not be stored");
        }
        return any;
    }

    private static long readCopy(File file) {
        String text = StateFiles.read(file);
        if (text == null) {
            return 0;
        }
        try {
            long v = Long.parseLong(text.trim());
            return v >= MIN_SECONDS && v < MAX_SECONDS ? v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void warnBack(String message) {
        if (!warnedBack) {
            warnedBack = true;
            log.accept("IBCMD " + message);
        }
    }

    /** UTC seconds of an HTTP date (RFC 1123, "Tue, 15 Nov 1994 08:12:31 GMT"), -1 when it is not one or not plausible. */
    public static long parseHttpDate(String header) {
        if (header == null) {
            return -1;
        }
        try {
            long s = ZonedDateTime.parse(header.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond();
            return s >= MIN_SECONDS && s < MAX_SECONDS ? s : -1;
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
