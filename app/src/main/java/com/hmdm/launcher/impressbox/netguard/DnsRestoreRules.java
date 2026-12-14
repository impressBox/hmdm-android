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

/**
 * Private-DNS restore when the old hostname is refused (pure). Android 10 checks that the host serves DNS-over-TLS,
 * resolving it through the private DNS that is current (the failed one), so restoring a hostname can keep answering
 * "host not serving". The restore then writes opportunistic (no host check), reports it, and tries the hostname again later.
 */
public final class DnsRestoreRules {

    /** Later tries of the hostname after a fallback to opportunistic: 2, 10, 30 min, then hourly, 8 tries in all. */
    public static final int MAX_HOST_RETRIES = 8;

    private DnsRestoreRules() {
    }

    /** True when a refused restore of this mode should fall back to opportunistic. */
    public static boolean fallBackToOpportunistic(String restoreMode, boolean hostNotServing) {
        return hostNotServing && "hostname".equals(restoreMode);
    }

    /** Delay before hostname try number {@code n} (0-based), -1 when no more tries are made. */
    public static long hostRetryDelayMs(int n) {
        if (n < 0 || n >= MAX_HOST_RETRIES) {
            return -1;
        }
        long[] first = {2, 10, 30};
        return (n < first.length ? first[n] : 60) * 60_000L;
    }

    /** A retry puts the hostname back only while the mode is still the opportunistic one the fallback wrote. */
    public static boolean retryStillWanted(String currentMode) {
        return "opportunistic".equals(currentMode);
    }
}
