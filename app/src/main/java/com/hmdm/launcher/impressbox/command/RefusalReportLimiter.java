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

import java.util.ArrayDeque;

/** At most {@code max} reports per window: failures in steps 1-2 are reported with little content and only this often. */
public final class RefusalReportLimiter {

    public static final int DEFAULT_MAX = 10;
    public static final long DEFAULT_WINDOW_SECONDS = 3600;

    private final int max;
    private final long windowSeconds;
    private final ArrayDeque<Long> times = new ArrayDeque<>();
    private int suppressed;

    public RefusalReportLimiter() {
        this(DEFAULT_MAX, DEFAULT_WINDOW_SECONDS);
    }

    public RefusalReportLimiter(int max, long windowSeconds) {
        this.max = max;
        this.windowSeconds = windowSeconds;
    }

    /** True when this report may leave the device now. */
    public synchronized boolean allow(long nowSeconds) {
        while (!times.isEmpty() && (times.peekFirst() <= nowSeconds - windowSeconds || times.peekFirst() > nowSeconds)) {
            times.pollFirst();
        }
        if (times.size() >= max) {
            suppressed++;
            return false;
        }
        times.addLast(nowSeconds);
        return true;
    }

    /** Reports held back since the last call; the next report that goes out says how many (and this resets it). */
    public synchronized int takeSuppressed() {
        int n = suppressed;
        suppressed = 0;
        return n;
    }
}
