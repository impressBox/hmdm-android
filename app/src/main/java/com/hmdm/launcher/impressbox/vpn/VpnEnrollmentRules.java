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

package com.hmdm.launcher.impressbox.vpn;

/**
 * The decisions of VpnEnrollment as pure functions (no Android, no I/O), so they can be tested on the JVM.
 *
 * - Same WireGuard key, only the device number changed ("renamed"): the cached registration and the running
 *   tunnel are kept, and the device enrols again in the background under the new number.
 * - The registrar answering 403 or 409 is a refusal. It never removes a cached registration. Repeats back
 *   off: 30 min, 1 h, 2 h, 4 h, 8 h, then every 12 h, counted per (number, key). A new number or a new key
 *   is a new request and may be tried at the normal pace. A success clears the count.
 * - The public key (never the private key) is written to a file in the app's external files directory
 *   so the provisioning tool can read it over ADB.
 */
public final class VpnEnrollmentRules {

    public static final long RECONFIRM_MS = 12 * 60 * 60 * 1000L;
    /** Minimum gap between two registrar requests while a tunnel is cached (also the first refusal wait). */
    public static final long MIN_RETRY_MS = 30 * 60 * 1000L;
    /** Gap between requests while nothing is cached and nothing was refused. */
    public static final long FIRST_RETRY_MS = 60 * 1000L;
    /** Wait after the 1st, 2nd, 3rd ... consecutive refusal; the last value repeats. */
    public static final long[] REFUSAL_BACKOFF_MS = {
            30 * 60 * 1000L, 60 * 60 * 1000L, 2 * 60 * 60 * 1000L, 4 * 60 * 60 * 1000L,
            8 * 60 * 60 * 1000L, 12 * 60 * 60 * 1000L};

    private VpnEnrollmentRules() {}

    public enum Kind {
        /** No cached registration for this key. */
        NONE,
        /** Cached registration for this key and this number. */
        EXACT,
        /** Cached registration for this key, but under another number. */
        RENAMED
    }

    /** What is cached in registration.json. */
    public static final class Cached {
        public String deviceId;
        public String publicKey;
        public String address;
        public long timeMs;
    }

    /** Consecutive refusals of one (number, key), kept across restarts. */
    public static final class Refusals {
        public int count;
        public long lastMs;
        public int status;
        public String deviceId;
        public String publicKey;
    }

    public static final class Decision {
        public Kind kind;
        /** Send a request to the registrar now. */
        public boolean attempt;
        /** Run the tunnel from the cached registration (also when only the number changed). */
        public boolean useCached;
    }

    public static boolean isRefusal(int httpStatus) {
        return httpStatus == 403 || httpStatus == 409;
    }

    public static Kind classify(Cached cached, String deviceId, String publicKey) {
        if (cached == null || publicKey == null || !publicKey.equals(cached.publicKey) || isEmpty(cached.address)) {
            return Kind.NONE;
        }
        return !isEmpty(deviceId) && deviceId.equals(cached.deviceId) ? Kind.EXACT : Kind.RENAMED;
    }

    /** The wait after the count-th consecutive refusal (count >= 1). */
    public static long refusalWaitMs(int count) {
        int i = Math.max(1, count) - 1;
        return REFUSAL_BACKOFF_MS[Math.min(i, REFUSAL_BACKOFF_MS.length - 1)];
    }

    public static Decision decide(long nowMs, String deviceId, String publicKey, Cached cached, boolean hubLost,
                                  long lastAttemptMs, Refusals refusals) {
        Decision d = new Decision();
        d.kind = classify(cached, deviceId, publicKey);
        // A cached tunnel for this key is never dropped, whatever the number or the registrar says
        d.useCached = d.kind != Kind.NONE;
        if (isEmpty(deviceId)) {
            return d;
        }
        long age = d.kind == Kind.EXACT ? elapsed(nowMs, cached.timeMs, RECONFIRM_MS + 1) : Long.MAX_VALUE;
        boolean due = d.kind != Kind.EXACT || age > RECONFIRM_MS || hubLost;
        long gap = d.kind == Kind.NONE ? FIRST_RETRY_MS : MIN_RETRY_MS;
        boolean allowed = elapsed(nowMs, lastAttemptMs, gap + 1) > gap;
        if (allowed && refusals != null && refusals.count > 0 && deviceId.equals(refusals.deviceId)
                && publicKey.equals(refusals.publicKey)) {
            long wait = refusalWaitMs(refusals.count);
            allowed = elapsed(nowMs, refusals.lastMs, wait) >= wait;
        }
        d.attempt = due && allowed;
        return d;
    }

    // A clock that went backwards must not block the next try for ever: treat it as "long ago"
    private static long elapsed(long nowMs, long thenMs, long ifBackwards) {
        long e = nowMs - thenMs;
        return e < 0 ? ifBackwards : e;
    }

    /** The refusal state after a failed request; null when the failure was not a refusal (count is kept). */
    public static Refusals afterFailure(Refusals previous, String deviceId, String publicKey, int httpStatus,
                                        long nowMs) {
        if (!isRefusal(httpStatus)) {
            return previous;
        }
        Refusals r = new Refusals();
        boolean same = previous != null && deviceId != null && deviceId.equals(previous.deviceId)
                && publicKey != null && publicKey.equals(previous.publicKey);
        r.count = same ? previous.count + 1 : 1;
        r.lastMs = nowMs;
        r.status = httpStatus;
        r.deviceId = deviceId;
        r.publicKey = publicKey;
        return r;
    }

    // ---- public key file for the provisioning tool --------------------------------------------------------------

    /**
     * What to put in vpn-public-key: the public key and a newline. Null when it must not be written: the text is
     * empty, or equals the private key (a caller that mixed the two up must not leak the private key).
     */
    public static String publicKeyFileContent(String publicKey, String privateKey) {
        if (isEmpty(publicKey)) {
            return null;
        }
        String key = publicKey.trim();
        if (privateKey != null && key.equals(privateKey.trim())) {
            return null;
        }
        return key + "\n";
    }

    /** True when the file must be (re)written: it is missing or holds another key. */
    public static boolean publicKeyFileNeedsWrite(String desired, String existing) {
        if (desired == null) {
            return false;
        }
        return existing == null || !existing.trim().equals(desired.trim());
    }

    private static boolean isEmpty(String s) {
        return s == null || s.isEmpty();
    }
}
