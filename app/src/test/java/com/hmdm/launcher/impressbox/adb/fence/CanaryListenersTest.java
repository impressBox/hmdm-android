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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.net.ServerSocket;

/** Real sockets on loopback. No rule exists in the test, so a listening canary is "accepted". */
public class CanaryListenersTest {

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    @Test
    public void nothingIsOpenUntilAskedFor() throws IOException {
        CanaryListeners c = new CanaryListeners(freePort(), freePort());
        assertFalse(c.listening());
    }

    @Test
    public void listenersAcceptWhenNoRuleRefusesThem() throws IOException {
        CanaryListeners c = new CanaryListeners(freePort(), freePort());
        try {
            Canaries r = c.check();
            assertEquals(CanaryResult.ACCEPTED, r.v4in);
            assertEquals(CanaryResult.ACCEPTED, r.v4out);
            // [::1] may not exist on the build machine: then it is unknown, never refused
            assertTrue(r.v6in == CanaryResult.ACCEPTED || r.v6in == CanaryResult.UNKNOWN);
            assertTrue(c.listening());
            assertTrue(r.anyMissing());
            assertFalse(r.fenced());
        } finally {
            c.close();
        }
    }

    @Test
    public void closedListenersAreUnknownNotGone() throws IOException {
        CanaryListeners c = new CanaryListeners(freePort(), freePort());
        c.ensureListening();
        c.close();
        assertFalse(c.listening());
    }

    @Test
    public void aPortTakenByAnotherProgramIsUnknown() throws IOException {
        try (ServerSocket taken = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            CanaryListeners c = new CanaryListeners(taken.getLocalPort(), freePort());
            try {
                Canaries r = c.check();
                assertEquals(CanaryResult.UNKNOWN, r.v4in);
                assertEquals(CanaryResult.ACCEPTED, r.v4out);
            } finally {
                c.close();
            }
        }
    }

    @Test
    public void checkingTwiceReusesTheListeners() throws IOException {
        CanaryListeners c = new CanaryListeners(freePort(), freePort());
        try {
            assertEquals(c.check(), c.check());
        } finally {
            c.close();
        }
    }
}
