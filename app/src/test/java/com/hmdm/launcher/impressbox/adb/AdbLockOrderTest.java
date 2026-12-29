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
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.shell.AdbPortProof;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The three paths that deadlocked (review N4) run together many times: an adbSession command on the push thread, the keeper's
 * own check, and the main thread's HMDM contact hooks and status read. The keeper's check is modelled the way AdbKeeper does
 * it: ENSURE_LOCK, then the manager monitor (tick, deadMan, activeExpiryMs). The Android parts are fakes. A deadlock shows as
 * the test timing out.
 */
public class AdbLockOrderTest {

    private static final long T0 = 1_800_000_000_000L;
    private static final int ROUNDS = 400;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final List<Throwable> failures = java.util.Collections.synchronizedList(new ArrayList<Throwable>());
    private final KeeperThread keeper = new KeeperThread("test-keeper", t -> failures.add(t));
    private final Object ensureLock = new Object();
    private final AtomicInteger unfinishedApplies = new AtomicInteger();
    private final AtomicInteger ensures = new AtomicInteger();
    private AdbSessionManager mgr;
    private ExecutorService pool;

    private void ensureLikeTheKeeper() {
        synchronized (ensureLock) {
            mgr.tick("on_demand", "on");
            mgr.deadMan("on_demand", "on");
            mgr.activeExpiryMs();
            ensures.incrementAndGet();
        }
    }

    private AdbSessionManager.Device device() {
        return new AdbSessionManager.Device() {
            @Override
            public void applySession(long expiresAtMs) {
                // AdbKeeper.setSession: nothing on the keeper thread, otherwise wait (bounded) for the keeper
                if (keeper.onKeeperThread()) {
                    return;
                }
                if (!keeper.runAndWait(AdbLockOrderTest.this::ensureLikeTheKeeper, 20_000)) {
                    unfinishedApplies.incrementAndGet();
                }
            }

            @Override
            public AdbSessionManager.Observation observe(boolean waitForPort) {
                return new AdbSessionManager.Observation(true, AdbPortProof.State.PROVEN, false, "proc");
            }

            @Override
            public BootSnapshot boot() {
                return new BootSnapshot(9, 50_000, T0, null);
            }

            @Override
            public boolean afterAdbd() {
                return true;
            }

            @Override
            public long nowMs() {
                return T0;
            }

            @Override
            public long elapsedMs() {
                return 50_000;
            }

            @Override
            public void scheduleCheck(long delayMs) {
                keeper.post(AdbLockOrderTest.this::ensureLikeTheKeeper, 60_000 + delayMs); // far away, as the real >= 1 s
            }
        };
    }

    @After
    public void stop() {
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    @Test(timeout = 60_000)
    public void commandKeeperCheckAndMainThreadHooksFinishTogether() throws Exception {
        mgr = new AdbSessionManager(new AdbSessionStore(new File(tmp.getRoot(), "session.json")),
                new HmdmContactStore(new File(tmp.getRoot(), "contact.txt")), device(), (t, s, m, p) -> { });
        pool = Executors.newFixedThreadPool(4);
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(4);
        final List<CommandResult> answers = java.util.Collections.synchronizedList(new ArrayList<CommandResult>());

        // 1. the push thread: open, prolong, close
        pool.execute(() -> run(start, done, () -> {
            for (int i = 0; i < ROUNDS; i++) {
                answers.add(mgr.handle("c" + i, "jump:anna", 5 + i % 3, "on", "on_demand"));
                if (i % 2 == 1) {
                    answers.add(mgr.handle("x" + i, "jump:anna", 0, "on", "on_demand"));
                }
            }
        }));
        // 2. the keeper's own periodic check and a config-update check
        pool.execute(() -> run(start, done, () -> {
            for (int i = 0; i < ROUNDS * 3; i++) {
                keeper.post(this::ensureLikeTheKeeper, 0);
                keeper.runAndWait(this::ensureLikeTheKeeper, 20_000);
            }
        }));
        // 3. the main thread: HMDM answered / failed hooks only post, they never wait
        pool.execute(() -> run(start, done, () -> {
            for (int i = 0; i < ROUNDS * 3; i++) {
                keeper.post(i % 2 == 0 ? (Runnable) mgr::hmdmAnswered : mgr::hmdmFailed, 0);
            }
        }));
        // 4. the status heartbeat: a volatile read, no lock
        pool.execute(() -> run(start, done, () -> {
            for (int i = 0; i < ROUNDS * 20; i++) {
                mgr.activeExpiryMs();
            }
        }));
        start.countDown();
        assertTrue("deadlock: the paths did not finish", done.await(50, TimeUnit.SECONDS));
        assertTrue(failures.toString(), failures.isEmpty());
        assertEquals("every command waited for the keeper and it answered in time", 0, unfinishedApplies.get());
        assertTrue(ensures.get() > 0);
        for (CommandResult r : answers) {
            assertEquals("the answer is the real outcome", CommandCode.OK, r.code);
        }
    }

    @Test(timeout = 20_000)
    public void statusReadDoesNotWaitForTheManagerMonitor() throws Exception {
        mgr = new AdbSessionManager(new AdbSessionStore(new File(tmp.getRoot(), "s2.json")),
                new HmdmContactStore(new File(tmp.getRoot(), "c2.txt")), device(), (t, s, m, p) -> { });
        mgr.handle("c1", "jump:anna", 10, "on", "on_demand");
        final CountDownLatch holding = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            synchronized (mgr) {
                holding.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        holder.start();
        assertTrue(holding.await(5, TimeUnit.SECONDS));
        assertEquals("read while the monitor is held elsewhere", T0 + 10 * 60_000L, mgr.activeExpiryMs());
        release.countDown();
        holder.join(5000);
    }

    private void run(CountDownLatch start, CountDownLatch done, Runnable body) {
        try {
            start.await();
            body.run();
        } catch (Throwable t) {
            failures.add(t);
        } finally {
            done.countDown();
        }
    }
}
