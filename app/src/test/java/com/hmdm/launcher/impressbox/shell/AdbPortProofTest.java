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

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

/** The adbd port counts as listening only when the shell's peer proof accepted the peer. */
public class AdbPortProofTest {

    private static AdbShell.Probe probe(AdbShell.Status status, int port) {
        return new AdbShell.Probe(status == AdbShell.Status.OK ? AdbShell.Level.SHELL : AdbShell.Level.NONE, status, port,
                status == AdbShell.Status.OK ? 2000 : -1, "", 0);
    }

    @Test
    public void nothingAcceptingIsClosedAndAsksNoOne() {
        AtomicInteger asked = new AtomicInteger();
        assertEquals(AdbPortProof.State.CLOSED, AdbPortProof.judge(false, () -> {
            asked.incrementAndGet();
            return null;
        }, () -> {
            asked.incrementAndGet();
            return null;
        }));
        assertEquals(0, asked.get());
    }

    @Test
    public void aFreshProofIsEnoughWithoutANewCheck() {
        AtomicInteger fresh = new AtomicInteger();
        assertEquals(AdbPortProof.State.PROVEN, AdbPortProof.judge(true, () -> probe(AdbShell.Status.OK, 5555), () -> {
            fresh.incrementAndGet();
            return null;
        }));
        assertEquals(0, fresh.get());
    }

    @Test
    public void aStaleFailureIsCheckedAgainOnceTheSocketAccepts() {
        assertEquals(AdbPortProof.State.PROVEN, AdbPortProof.judge(true, () -> probe(AdbShell.Status.UNREACHABLE, 0),
                () -> probe(AdbShell.Status.OK, 5555)));
    }

    @Test
    public void aPeerThatCannotProveItselfIsNotAdbd() {
        assertEquals(AdbPortProof.State.UNPROVEN, AdbPortProof.judge(true, () -> probe(AdbShell.Status.UNTRUSTED, 5555),
                () -> probe(AdbShell.Status.UNTRUSTED, 5555)));
        assertEquals(AdbPortProof.State.UNPROVEN, AdbPortProof.judge(true, () -> null, () -> probe(AdbShell.Status.UNAUTHORIZED, 5555)));
        assertEquals(AdbPortProof.State.UNPROVEN, AdbPortProof.judge(true, () -> probe(AdbShell.Status.OK, 0), () -> null));
    }
}
