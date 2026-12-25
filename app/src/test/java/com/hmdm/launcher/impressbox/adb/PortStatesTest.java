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
package com.hmdm.launcher.impressbox.adb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.shell.AdbPortProof;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

public class PortStatesTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void threeStatesHaveOwnNames() {
        assertEquals("proven", PortStates.wireName(AdbPortProof.State.PROVEN));
        assertEquals("answersUnproven", PortStates.wireName(AdbPortProof.State.UNPROVEN));
        assertEquals("notListening", PortStates.wireName(AdbPortProof.State.CLOSED));
    }

    @Test
    public void wirelessDebuggingIsSwitchedOnOnlyWhenNothingAnswers() {
        assertTrue(PortStates.mayEnableWireless(AdbPortProof.State.CLOSED, true, true));
        assertFalse("answers but unproven: no switch-on", PortStates.mayEnableWireless(AdbPortProof.State.UNPROVEN, true, true));
        assertFalse(PortStates.mayEnableWireless(AdbPortProof.State.PROVEN, true, true));
        assertFalse(PortStates.mayEnableWireless(AdbPortProof.State.CLOSED, false, true));
        assertFalse(PortStates.mayEnableWireless(AdbPortProof.State.CLOSED, true, false));
    }

    @Test
    public void adbSessionAnswerSeparatesUnprovenFromNotListening() {
        for (AdbPortProof.State st : AdbPortProof.State.values()) {
            final AdbPortProof.State state = st;
            AdbSessionManager.Device dev = new AdbSessionManager.Device() {
                @Override public void applySession(long e) { }
                @Override public AdbSessionManager.Observation observe(boolean w) {
                    return new AdbSessionManager.Observation(true, state, false, "proc");
                }
                @Override public BootSnapshot boot() { return new BootSnapshot(3, 1000, 1_800_000_000_000L, null); }
                @Override public long nowMs() { return 1_800_000_000_000L; }
                @Override public long elapsedMs() { return 1000; }
                @Override public void scheduleCheck(long d) { }
                @Override public boolean afterAdbd() { return true; }
            };
            AdbSessionManager m = new AdbSessionManager(new AdbSessionStore(new File(tmp.getRoot(), st + "-s.json")),
                    new HmdmContactStore(new File(tmp.getRoot(), st + "-c.txt")), dev, (t, sv, msg, p) -> { });
            CommandResult r = m.handle("c-" + st, "jump:anna", 5, "on", "on_demand");
            assertEquals(PortStates.wireName(st), r.data.get("portState").asText());
            assertEquals(st == AdbPortProof.State.PROVEN ? 5555 : 0, r.data.get("tcpPort").asInt());
            assertEquals(st == AdbPortProof.State.PROVEN, r.data.get("tcpListening").asBoolean());
            if (st == AdbPortProof.State.UNPROVEN) {
                assertTrue(r.message, r.message.contains("answers but is not proved"));
            }
        }
    }
}
