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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.netguard.GuardStore;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class StartupSequenceTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** Steps with a network guard recovery that never returns, started the way NetGuardCommands starts it. */
    private static final class Steps implements StartupSequence.Steps {
        final List<String> calls = Collections.synchronizedList(new ArrayList<String>());
        final SingleFlight recovery = new SingleFlight();
        final CountDownLatch forever = new CountDownLatch(1);
        final CountDownLatch recoveryEntered = new CountDownLatch(1);
        boolean failUnhide;

        @Override
        public void unhideHiddenPlayer() {
            calls.add("unhide");
            if (failUnhide) {
                throw new IllegalStateException("dpm refused");
            }
        }

        @Override
        public void buildNetworkGuard() {
            calls.add("guard");
        }

        @Override
        public void buildRuntime() {
            calls.add("runtime");
        }

        @Override
        public void startNetworkGuardRecovery() {
            calls.add("recovery");
            recovery.start(() -> {
                recoveryEntered.countDown();
                try {
                    forever.await();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }, "test-recovery");
        }

        @Override
        public void resolveGeneric() {
            calls.add("resolve");
        }
    }

    @Test
    public void resolvePendingReturnsAtOnceWhileTheGuardRecoveryBlocksForever() throws Exception {
        final Steps steps = new Steps();
        final CountDownLatch done = new CountDownLatch(1);
        Thread caller = new Thread(() -> {
            StartupSequence.run(steps, line -> { });
            done.countDown();
        });
        caller.start();
        try {
            assertTrue("the start sequence must not wait for the recovery", done.await(2, TimeUnit.SECONDS));
            assertTrue(steps.recoveryEntered.await(2, TimeUnit.SECONDS));
            assertTrue("the recovery still runs", steps.recovery.running());
            assertEquals(java.util.Arrays.asList("unhide", "guard", "runtime", "recovery", "resolve"), steps.calls);
        } finally {
            steps.forever.countDown();
            caller.join(2000);
        }
    }

    @Test
    public void aStepThatThrowsIsLoggedAndTheNextOnesStillRun() {
        Steps steps = new Steps();
        steps.failUnhide = true;
        final List<String> warnings = new ArrayList<>();
        StartupSequence.run(steps, warnings::add);
        steps.forever.countDown();
        assertEquals(java.util.Arrays.asList("unhide", "guard", "runtime", "recovery", "resolve"), steps.calls);
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("hidden player repair"));
    }

    @Test
    public void aSecondRecoveryIsNotStartedWhileTheFirstRuns() throws Exception {
        Steps steps = new Steps();
        steps.startNetworkGuardRecovery();
        assertTrue(steps.recoveryEntered.await(2, TimeUnit.SECONDS));
        assertFalse(steps.recovery.start(() -> { }, "second"));
        steps.forever.countDown();
        long end = System.currentTimeMillis() + 2000;
        while (steps.recovery.running() && System.currentTimeMillis() < end) {
            Thread.sleep(5);
        }
        assertFalse(steps.recovery.running());
    }

    /**
     * The hold rule of NetGuardCommands: the generic resolver leaves a netguard command alone while the guard record is
     * on disk or the recovery runs, and answers it again only when both are over.
     */
    @Test
    public void theHoldRuleStopsTheGenericResolverWhileTheGuardOwnsTheCommand() throws Exception {
        File guardFile = new File(tmp.getRoot(), "guard.json");
        GuardStore guardStore = new GuardStore(guardFile);
        SingleFlight recovery = new SingleFlight();
        PendingStore pending = new PendingStore(new File(tmp.getRoot(), "pending.json"));
        pending.setHold(r -> "netguard".equals(r.awaiting) && (guardStore.exists() || recovery.running()));
        assertTrue(pending.put(new PendingStore.Record("net-1", "setProxy", "user:1", "netguard", 0, 1000, 1200)));

        // 1. the guard record exists, the recovery thread is not running yet
        Files.write(guardFile.toPath(), "{}".getBytes("UTF-8"));
        assertEquals(0, pending.resolve(41, 100000).size());
        assertEquals(1, pending.all().size());

        // 2. the record is cleared by the restore but the recovery has not sent the result yet
        final CountDownLatch release = new CountDownLatch(1);
        recovery.start(() -> {
            try {
                release.await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "test-recovery");
        assertTrue(guardFile.delete());
        assertEquals(0, pending.resolve(41, 100001).size());
        assertEquals(1, pending.all().size());

        // 3. recovery over, nothing owns the command: reported as lost
        release.countDown();
        long end = System.currentTimeMillis() + 2000;
        while (recovery.running() && System.currentTimeMillis() < end) {
            Thread.sleep(5);
        }
        List<PendingStore.Due> due = pending.resolve(41, 100002);
        assertEquals(1, due.size());
        assertEquals(CommandCode.FAILED, due.get(0).result.code);
    }
}
