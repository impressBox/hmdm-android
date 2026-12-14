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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.security.KeyPair;
import java.util.Collections;

/** Verifier with the disk-backed id store, then the executor: the path a push takes, without Android. */
public class CommandPushPathTest {

    private static final String KID = "test-unit";
    private static final String ID1 = "11111111-1111-4111-8111-111111111111";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private KeyPair pair;
    private long now = TestSupport.NOW;
    private int ran;
    private HandlerRegistry handlers;

    @Before
    public void setUp() throws Exception {
        pair = TestSupport.newKeyPair();
        handlers = new HandlerRegistry().register("reboot", r -> {
            ran++;
            return CommandOutcome.done(CommandResult.ok("ok"));
        });
    }

    private CommandVerifier verifier() {
        return new CommandVerifier(CommandKeyRing.forUnitTests(Collections.singletonMap(KID, pair.getPublic())),
                () -> now, new FileSeenIdStore(new File(tmp.getRoot(), "seen.txt")));
    }

    private String envelope(String id) throws Exception {
        return TestSupport.sign(pair, KID, TestSupport.payload(id, TestSupport.DEVICE, "reboot", "{}", now - 10, now + 500));
    }

    private CommandExecutor executor() {
        return new CommandExecutor(new DeviceEnv() {
            public int sdk() {
                return 34;
            }

            public boolean has(CommandPolicy.Level l) {
                return true;
            }

            public String reached() {
                return "owner";
            }
        }, () -> now, new LimitTracker(new File(tmp.getRoot(), "limits.txt")),
                new PendingStore(new File(tmp.getRoot(), "pending.json")), (level, line) -> { });
    }

    @Test
    public void aSignedCommandRunsOnceAndItsReplayAfterARestartIsADuplicate() throws Exception {
        String env = envelope(ID1);
        VerifyResult v = verifier().verify(env, TestSupport.DEVICE);
        assertTrue(v.toString(), v.accepted());
        assertEquals(CommandCode.OK, executor().execute(CommandRequest.of(v.command), handlers).code);
        assertEquals(1, ran);

        VerifyResult replay = verifier().verify(env, TestSupport.DEVICE); // new verifier = new process, same disk
        assertEquals(CommandCode.DUPLICATE, replay.code);
        assertEquals(ID1, replay.id);
        assertEquals("reboot", replay.cmd);
        assertEquals("test:unit", replay.actor);
    }

    @Test
    public void refusalsOfSteps4To8CarryTheIdentity() throws Exception {
        VerifyResult wrong = verifier().verify(envelope(ID1), "OTHER-DEVICE");
        assertEquals(CommandCode.WRONG_DEVICE, wrong.code);
        assertEquals(ID1, wrong.id);
        String badSig = envelope(ID1).replaceAll("\\.[^.]+$", ".AAAA");
        VerifyResult bad = verifier().verify(badSig, TestSupport.DEVICE);
        assertEquals(CommandCode.BAD_SIGNATURE, bad.code);
        assertEquals(null, bad.id);
    }
}
