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

package com.hmdm.launcher.impressbox.shell;

import java.util.function.Supplier;

/**
 * Whether adbd is listening on the local TCP port, judged without trusting a bare connect: something that accepts a
 * connection on 127.0.0.1 may be an app. Port state is PROVEN only when the shell's peer proof ({@link PeerProof}, run
 * inside {@link AdbShell}) accepted the peer. Pure; the cheap socket check and the shell probes are given.
 */
public final class AdbPortProof {

    public enum State {
        /** Nothing accepts a connection. */
        CLOSED,
        /** Something accepts, but it did not pass the peer proof (an impostor, or adbd that does not accept our key). */
        UNPROVEN,
        /** The system's adbd, proved. */
        PROVEN
    }

    private AdbPortProof() {
    }

    /**
     * @param somethingAccepts a cheap local connect worked
     * @param cached           the shell's check when still fresh (may be older than the connect above)
     * @param fresh            a new shell check; used only when the cached one is not a proof
     */
    public static State judge(boolean somethingAccepts, Supplier<AdbShell.Probe> cached, Supplier<AdbShell.Probe> fresh) {
        if (!somethingAccepts) {
            return State.CLOSED;
        }
        if (proves(cached.get())) {
            return State.PROVEN;
        }
        return proves(fresh.get()) ? State.PROVEN : State.UNPROVEN;
    }

    private static boolean proves(AdbShell.Probe p) {
        return p != null && p.status == AdbShell.Status.OK && p.port > 0;
    }
}
