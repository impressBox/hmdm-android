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
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * "Now" for the expiry check and the rate limits: the Date header of the latest accepted answer of the HMDM server,
 * carried forward with the monotonic clock, so a device with a wrong clock still judges iat and exp by server time.
 * Without any header it falls back to the device clock (never below the persisted maximum).
 *
 * <p>The clock never goes back. The highest server time ever accepted is kept in a small file (written when it has
 * advanced by {@link #PERSIST_STEP_SECONDS}, so the file may lag the true maximum by that much). A Date header below
 * the maximum (this boot's anchor, or the persisted value after a restart or a reboot, when the monotonic clock starts
 * over) is ignored and logged once; an accepted header only ever moves the anchor forward. A Date far ahead of a
 * plausible device clock is ignored too, so one wrong answer cannot park the clock in the future for good.
 */
public final class ServerClock implements ServerTimeSource {

    /** 2020-01-01 and 2100-01-01 UTC: a Date outside these is not believed. */
    static final long MIN_SECONDS = 1577836800L;
    static final long MAX_SECONDS = 4102444800L;

    /** The file is rewritten when the maximum is this far past the stored value. */
    static final long PERSIST_STEP_SECONDS = 300;
    /** A device clock from 2026-01-01 on is taken as plausible; a Date more than 400 days past it is not believed. */
    static final long PLAUSIBLE_DEVICE_SECONDS = 1767225600L;
    static final long MAX_AHEAD_OF_DEVICE_SECONDS = 400L * 86400L;

    private final LongSupplier monotonicMillis;
    private final LongSupplier deviceMillis;
    private Consumer<String> log = s -> { };
    private File stateFile;
    private long persistedMax; // seconds, the highest value on disk (0 = none)
    private long serverMillisAtObservation = -1;
    private long monotonicAtObservation;
    private boolean warnedBack;
    private boolean warnedAhead;
    private boolean warnedWrite;

    public ServerClock(LongSupplier monotonicMillis, LongSupplier deviceMillis) {
        this.monotonicMillis = monotonicMillis;
        this.deviceMillis = deviceMillis;
    }

    /**
     * Connects the clock to its state file and a log. Reads the persisted maximum; an anchor taken from a header seen
     * before this call that lies below it is dropped. Calling it again with the same file changes nothing.
     */
    public synchronized void attach(File file, Consumer<String> logger) {
        if (stateFile != null && stateFile.equals(file)) {
            return;
        }
        this.stateFile = file;
        if (logger != null) {
            this.log = logger;
        }
        String text = StateFiles.read(file);
        long stored = 0;
        if (text != null) {
            try {
                stored = Long.parseLong(text.trim());
            } catch (NumberFormatException e) {
                stored = 0;
            }
            if (stored < MIN_SECONDS || stored >= MAX_SECONDS) {
                stored = 0;
            }
        }
        persistedMax = Math.max(persistedMax, stored);
        if (serverMillisAtObservation >= 0 && anchoredSeconds() < persistedMax - 1) {
            serverMillisAtObservation = -1;
            warnBack("Date header before the stored server time ignored");
        }
    }

    /** Called with the Date header of an HMDM answer; a missing, unreadable or backward header changes nothing. */
    public synchronized void observeDateHeader(String header) {
        long seconds = parseHttpDate(header);
        if (seconds < 0) {
            return;
        }
        long floor = Math.max(persistedMax, serverMillisAtObservation >= 0 ? anchoredSeconds() : 0);
        if (seconds < floor - 1) {
            warnBack("Date header earlier than the server time already seen ignored");
            return;
        }
        long device = deviceMillis.getAsLong() / 1000;
        if (device >= PLAUSIBLE_DEVICE_SECONDS && seconds > device + MAX_AHEAD_OF_DEVICE_SECONDS) {
            if (!warnedAhead) {
                warnedAhead = true;
                log.accept("IBCMD server Date header far ahead of the device clock ignored");
            }
            return;
        }
        long millis = seconds * 1000;
        if (serverMillisAtObservation >= 0) {
            millis = Math.max(millis, serverMillisAtObservation + elapsed());
        }
        serverMillisAtObservation = millis;
        monotonicAtObservation = monotonicMillis.getAsLong();
        persist(millis / 1000);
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
            return Math.max(deviceMillis.getAsLong() / 1000, persistedMax);
        }
        return anchoredSeconds();
    }

    private long elapsed() {
        return Math.max(0, monotonicMillis.getAsLong() - monotonicAtObservation);
    }

    private long anchoredSeconds() {
        return (serverMillisAtObservation + elapsed()) / 1000;
    }

    private void persist(long seconds) {
        if (stateFile == null || seconds < persistedMax + PERSIST_STEP_SECONDS) {
            return;
        }
        if (StateFiles.writeAtomic(stateFile, Long.toString(seconds) + "\n")) {
            persistedMax = seconds;
        } else if (!warnedWrite) {
            warnedWrite = true;
            log.accept("IBCMD server time could not be stored");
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
