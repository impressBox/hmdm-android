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

/** The three canary results: v4in (INPUT half), v4out (local OUTPUT half) and v6in (IPv6 half). */
public final class Canaries {
    public final CanaryResult v4in;
    public final CanaryResult v4out;
    public final CanaryResult v6in;

    public Canaries(CanaryResult v4in, CanaryResult v4out, CanaryResult v6in) {
        this.v4in = v4in;
        this.v4out = v4out;
        this.v6in = v6in;
    }

    public static Canaries allRefused() {
        return new Canaries(CanaryResult.REFUSED, CanaryResult.REFUSED, CanaryResult.REFUSED);
    }

    /** "fenced": all three refused. */
    public boolean fenced() {
        return v4in == CanaryResult.REFUSED && v4out == CanaryResult.REFUSED && v6in == CanaryResult.REFUSED;
    }

    /** At least one half is shown to be gone. Unknown is not gone. */
    public boolean anyMissing() {
        return v4in == CanaryResult.ACCEPTED || v4out == CanaryResult.ACCEPTED || v6in == CanaryResult.ACCEPTED;
    }

    /** The IPv4 halves only (the IPv6 filter table is not in the kernel, so the IPv6 canary says nothing). */
    public boolean fencedV4() {
        return v4in == CanaryResult.REFUSED && v4out == CanaryResult.REFUSED;
    }

    public boolean anyMissingV4() {
        return v4in == CanaryResult.ACCEPTED || v4out == CanaryResult.ACCEPTED;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Canaries && ((Canaries) o).v4in == v4in && ((Canaries) o).v4out == v4out
                && ((Canaries) o).v6in == v6in;
    }

    @Override
    public int hashCode() {
        return (v4in.ordinal() * 3 + v4out.ordinal()) * 3 + v6in.ordinal();
    }
}
