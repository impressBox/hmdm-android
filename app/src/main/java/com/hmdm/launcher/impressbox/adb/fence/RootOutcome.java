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
package com.hmdm.launcher.impressbox.adb.fence;

/** What a root run came to: done, a failure that may pass (soft, retry after 5 minutes) or one that will not (hard, next boot). */
public final class RootOutcome {
    public enum Kind { OK, SOFT, HARD }

    public static final String V6_UNAVAILABLE = "v6_unavailable";

    public final Kind kind;
    /** Short code: no_root_route, unsupported_route, no_su, no_iptables, no_match, lock_busy, root_timeout, ... */
    public final String reason;

    private RootOutcome(Kind kind, String reason) {
        this.kind = kind;
        this.reason = reason;
    }

    public static RootOutcome ok() {
        return new RootOutcome(Kind.OK, null);
    }

    /**
     * The apply worked for IPv4 and the kernel has no IPv6 filter table, so the IPv6 half cannot be loaded. A success for
     * the machine (the IPv4 half is the fence), with the reason {@link #V6_UNAVAILABLE} to say so.
     */
    public static RootOutcome okV6Unavailable() {
        return new RootOutcome(Kind.OK, V6_UNAVAILABLE);
    }

    public boolean isV6Unavailable() {
        return kind == Kind.OK && V6_UNAVAILABLE.equals(reason);
    }

    public static RootOutcome soft(String reason) {
        return new RootOutcome(Kind.SOFT, reason);
    }

    public static RootOutcome hard(String reason) {
        return new RootOutcome(Kind.HARD, reason);
    }
}
