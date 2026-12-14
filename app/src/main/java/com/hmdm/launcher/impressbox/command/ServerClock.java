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

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.LongSupplier;

/**
 * "Now" for the expiry check: the Date header of the latest answer of the HMDM server (sync, long poll), carried
 * forward with the monotonic clock, so a device with a wrong clock still judges iat and exp by server time. The
 * header is read of this boot only (the monotonic clock restarts at boot, nothing is stored). Without any header it
 * falls back to the device clock.
 */
public final class ServerClock implements ServerTimeSource {

    /** 2020-01-01 and 2100-01-01 UTC: a Date outside these is not believed. */
    static final long MIN_SECONDS = 1577836800L;
    static final long MAX_SECONDS = 4102444800L;

    private final LongSupplier monotonicMillis;
    private final LongSupplier deviceMillis;
    private long serverMillisAtObservation = -1;
    private long monotonicAtObservation;

    public ServerClock(LongSupplier monotonicMillis, LongSupplier deviceMillis) {
        this.monotonicMillis = monotonicMillis;
        this.deviceMillis = deviceMillis;
    }

    /** Called with the Date header of an HMDM answer; a missing or unreadable header changes nothing. */
    public synchronized void observeDateHeader(String header) {
        long seconds = parseHttpDate(header);
        if (seconds < 0) {
            return;
        }
        serverMillisAtObservation = seconds * 1000;
        monotonicAtObservation = monotonicMillis.getAsLong();
    }

    public synchronized boolean hasServerTime() {
        return serverMillisAtObservation >= 0;
    }

    @Override
    public synchronized long nowSeconds() {
        if (serverMillisAtObservation < 0) {
            return deviceMillis.getAsLong() / 1000;
        }
        long elapsed = Math.max(0, monotonicMillis.getAsLong() - monotonicAtObservation);
        return (serverMillisAtObservation + elapsed) / 1000;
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
