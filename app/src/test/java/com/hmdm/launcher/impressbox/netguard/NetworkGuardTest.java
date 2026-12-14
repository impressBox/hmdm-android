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

package com.hmdm.launcher.impressbox.netguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.StateFiles;
import com.hmdm.launcher.impressbox.netguard.NetworkGuard.Outcome;
import com.hmdm.launcher.impressbox.netguard.NetworkGuard.Verdict;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public class NetworkGuardTest {

    private static final long T0 = 1_800_000_000_000L;
    private static final long PROBE_COST_MS = 1_000;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File file;
    private Fake dev;
    private Rec events;
    private GuardStore store;
    private NetworkGuard guard;

    /** The device with a clock that only moves when the guard sleeps or probes. */
    private static final class Fake implements NetworkGuard.Device {
        long now = T0;
        long elapsed = 500_000;
        long bootCount = 7;
        /** The n-th probe (1-based, counted over the whole test) is the first that answers. */
        int okFromProbe = Integer.MAX_VALUE;
        int probes;
        int restoreFailsLeft;
        boolean interruptOnSleep;
        final List<String> restored = new ArrayList<>();
        Runnable onProbe;

        @Override
        public void restore(String kind, String previous) throws Exception {
            if (restoreFailsLeft > 0) {
                restoreFailsLeft--;
                throw new Exception("wifi service dead");
            }
            restored.add(kind + ":" + previous);
        }

        @Override
        public boolean hmdmReachable() {
            probes++;
            if (onProbe != null) {
                onProbe.run();
            }
            advance(PROBE_COST_MS);
            return probes >= okFromProbe;
        }

        @Override
        public BootSnapshot boot() {
            return new BootSnapshot(bootCount, elapsed, now, null);
        }

        @Override
        public long nowMs() {
            return now;
        }

        @Override
        public long elapsedMs() {
            return elapsed;
        }

        @Override
        public void sleep(long ms) throws InterruptedException {
            if (interruptOnSleep) {
                throw new InterruptedException();
            }
            advance(ms);
        }

        void advance(long ms) {
            now += ms;
            elapsed += ms;
        }

        void reboot(boolean withBootCount) {
            if (withBootCount) {
                bootCount++;
            }
            elapsed = 20_000;
            now += 120_000;
        }
    }

    private static final class Rec implements NetworkGuard.Events {
        final List<String> types = new ArrayList<>();
        final List<Map<String, Object>> payloads = new ArrayList<>();

        @Override
        public void emit(String type, String severity, String message, Map<String, Object> payload) {
            types.add(type);
            payloads.add(payload);
        }
    }

    /** A change that records what the guard asked of it. */
    private static final class Fx implements NetworkGuard.Change {
        final String kind;
        String captured = "{\"ssid\":\"old\"}";
        String refined;
        boolean captureThrows;
        boolean applyThrows;
        Error applyDies;
        int applied;
        Runnable duringApply;

        Fx(String kind) {
            this.kind = kind;
        }

        @Override
        public String kind() {
            return kind;
        }

        @Override
        public String capture() throws Exception {
            if (captureThrows) {
                throw new Exception("no wifi service");
            }
            return captured;
        }

        @Override
        public String apply() throws Exception {
            applied++;
            if (duringApply != null) {
                duringApply.run();
            }
            if (applyDies != null) {
                throw applyDies;
            }
            if (applyThrows) {
                throw new Exception("addNetwork returned -1");
            }
            return refined;
        }
    }

    @Before
    public void setUp() {
        file = new File(tmp.getRoot(), "netguard/pending.json");
        dev = new Fake();
        events = new Rec();
        store = new GuardStore(file);
        guard = new NetworkGuard(store, dev, events);
    }

    private NetworkGuard freshProcess() {
        return new NetworkGuard(new GuardStore(file), dev, events);
    }

    // --- normal paths ---------------------------------------------------------------------------------------

    @Test
    public void keepsTheChangeWhenHmdmAnswersAtOnce() {
        dev.okFromProbe = 1;
        Fx fx = new Fx("setProxy");
        Outcome o = guard.run("c1", fx, 90);
        assertEquals(Verdict.KEPT, o.verdict);
        assertEquals(CommandCode.OK, o.verdict.code);
        assertEquals(1, o.probes);
        assertEquals(1, fx.applied);
        assertTrue(dev.restored.isEmpty());
        assertFalse(store.exists());
        assertEquals(java.util.Arrays.asList(NetworkGuard.EVENT_STARTED, NetworkGuard.EVENT_APPLIED,
                NetworkGuard.EVENT_KEPT), events.types);
        assertEquals("c1", events.payloads.get(2).get("cmdId"));
        assertEquals(1, events.payloads.get(2).get("probes"));
    }

    @Test
    public void keepsTheChangeWhenHmdmAnswersLate() {
        dev.okFromProbe = 6;
        Outcome o = guard.run("c1", new Fx("wifiAdd"), 90);
        assertEquals(Verdict.KEPT, o.verdict);
        assertEquals(6, o.probes);
        assertTrue(dev.restored.isEmpty());
        assertFalse(store.exists());
    }

    @Test
    public void restoresWhenHmdmNeverAnswers() {
        Fx fx = new Fx("wifiAdd");
        fx.refined = "{\"ssid\":\"old\",\"added\":42}";
        Outcome o = guard.run("c1", fx, 60);
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(CommandCode.ROLLED_BACK, o.verdict.code);
        assertEquals(java.util.Arrays.asList("wifiAdd:{\"ssid\":\"old\",\"added\":42}"), dev.restored);
        assertFalse(store.exists());
        // 60 s window: probes at about 3 s, then every 5 s (plus the 1 s probe), the last one at or after the end
        assertTrue("probes " + o.probes, o.probes >= 8 && o.probes <= 12);
        assertTrue("waited " + o.waitedMs, o.waitedMs >= 60_000 && o.waitedMs <= 66_000);
        assertEquals(NetworkGuard.EVENT_ROLLED_BACK, events.types.get(events.types.size() - 1));
        Map<String, Object> p = events.payloads.get(events.payloads.size() - 1);
        assertEquals(false, p.get("reachableAfterRestore"));
        assertEquals(false, p.get("recovered"));
    }

    @Test
    public void reportsWhetherHmdmIsBackAfterTheRestore() {
        // does not answer in the window, answers once the old state is back
        dev.okFromProbe = 7;
        Outcome o = guard.run("c1", new Fx("setPrivateDns"), 30);
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(true, events.payloads.get(events.payloads.size() - 1).get("reachableAfterRestore"));
    }

    @Test
    public void verifySecondsAreClamped() {
        assertEquals(90, NetworkGuard.clampVerifySeconds(0));
        assertEquals(90, NetworkGuard.clampVerifySeconds(-5));
        assertEquals(30, NetworkGuard.clampVerifySeconds(5));
        assertEquals(300, NetworkGuard.clampVerifySeconds(9999));
        assertEquals(120, NetworkGuard.clampVerifySeconds(120));
        Outcome o = guard.run("c1", new Fx("setProxy"), 1);
        assertTrue(o.waitedMs >= 30_000);
    }

    // --- the record comes first -----------------------------------------------------------------------------

    @Test
    public void recordIsOnDiskBeforeApplyAndHoldsNoArguments() {
        final AtomicReference<GuardRecord> seen = new AtomicReference<>();
        final AtomicReference<String> raw = new AtomicReference<>();
        Fx fx = new Fx("wifiAdd");
        fx.duringApply = () -> {
            seen.set(store.read());
            raw.set(StateFiles.read(file));
        };
        dev.okFromProbe = 1;
        guard.run("c1", fx, 90);
        GuardRecord r = seen.get();
        assertNotNull(r);
        assertEquals(GuardRecord.PREPARED, r.phase);
        assertEquals("wifiAdd", r.kind);
        assertEquals("c1", r.cmdId);
        assertEquals("{\"ssid\":\"old\"}", r.previous);
        assertEquals(T0 + 90_000, r.deadlineWallMs);
        assertFalse(raw.get().contains("passphrase"));
    }

    @Test
    public void recordIsVerifyingWhileWaitingWithTheRefinedState() {
        final AtomicReference<GuardRecord> seen = new AtomicReference<>();
        dev.onProbe = () -> seen.compareAndSet(null, store.read());
        dev.okFromProbe = 1;
        Fx fx = new Fx("wifiAdd");
        fx.refined = "{\"added\":9}";
        guard.run("c1", fx, 90);
        assertEquals(GuardRecord.VERIFYING, seen.get().phase);
        assertEquals("{\"added\":9}", seen.get().previous);
    }

    @Test
    public void nothingIsAppliedWhenTheRecordCannotBeWritten() throws Exception {
        File blocked = new File(tmp.getRoot(), "blocked");
        assertTrue(blocked.mkdirs()); // a non-empty directory where the file should be
        assertTrue(new File(blocked, "x").createNewFile());
        NetworkGuard g = new NetworkGuard(new GuardStore(blocked), dev, events);
        Fx fx = new Fx("setProxy");
        Outcome o = g.run("c1", fx, 90);
        assertEquals(Verdict.NOT_STARTED, o.verdict);
        assertEquals(CommandCode.FAILED, o.verdict.code);
        assertEquals(0, fx.applied);
        assertEquals(NetworkGuard.EVENT_FAILED, events.types.get(0));
    }

    @Test
    public void nothingIsAppliedWhenTheStateCannotBeCaptured() {
        Fx fx = new Fx("setProxy");
        fx.captureThrows = true;
        assertEquals(Verdict.NOT_STARTED, guard.run("c1", fx, 90).verdict);
        assertEquals(0, fx.applied);
        assertFalse(store.exists());

        Fx none = new Fx("setProxy");
        none.captured = null;
        assertEquals(Verdict.NOT_STARTED, guard.run("c2", none, 90).verdict);
        assertEquals(0, none.applied);
        assertFalse(store.exists());
    }

    // --- failures inside apply ------------------------------------------------------------------------------

    @Test
    public void failedApplyRestoresAndSaysFailed() {
        Fx fx = new Fx("wifiAdd");
        fx.applyThrows = true;
        Outcome o = guard.run("c1", fx, 90);
        assertEquals(Verdict.APPLY_FAILED, o.verdict);
        assertEquals(CommandCode.FAILED, o.verdict.code);
        assertEquals(1, dev.restored.size());
        assertFalse(store.exists());
        assertTrue(events.types.contains(NetworkGuard.EVENT_FAILED));
    }

    @Test
    public void failedApplyAndFailedRestoreKeepsTheRecord() {
        Fx fx = new Fx("wifiAdd");
        fx.applyThrows = true;
        dev.restoreFailsLeft = 99;
        Outcome o = guard.run("c1", fx, 90);
        assertEquals(Verdict.ROLLBACK_FAILED, o.verdict);
        assertTrue(store.exists());
        assertEquals(GuardRecord.RESTORING, store.read().phase);
    }

    // --- one at a time --------------------------------------------------------------------------------------

    @Test
    public void secondChangeFromAnotherThreadIsRefusedWhileOneRuns() throws Exception {
        final AtomicReference<Outcome> second = new AtomicReference<>();
        final Fx other = new Fx("setPrivateDns");
        dev.onProbe = () -> {
            if (second.get() == null) {
                Thread t = new Thread(() -> second.set(guard.run("c2", other, 90)));
                t.start();
                try {
                    t.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        dev.okFromProbe = 2;
        Outcome first = guard.run("c1", new Fx("wifiAdd"), 90);
        assertEquals(Verdict.KEPT, first.verdict);
        assertEquals(Verdict.BUSY, second.get().verdict);
        assertEquals(CommandCode.REFUSED, second.get().verdict.code);
        assertEquals(0, other.applied);
    }

    @Test
    public void nothingStartsWhileARecordIsUnfinished() {
        Fx crash = new Fx("wifiAdd");
        crash.applyDies = new Error("process killed");
        try {
            guard.run("c1", crash, 90);
        } catch (Error expected) {
            // the process "died": the record stays
        }
        assertTrue(guard.busy());
        Fx next = new Fx("setProxy");
        Outcome o = freshProcess().run("c2", next, 90);
        assertEquals(Verdict.BUSY, o.verdict);
        assertEquals(0, next.applied);
    }

    // --- crash and reboot in the middle ---------------------------------------------------------------------

    @Test
    public void noRecordMeansNothingToRecover() {
        assertNull(guard.recover());
    }

    @Test
    public void crashInsideApplyIsRestoredAtNextStart() {
        Fx fx = new Fx("wifiAdd");
        fx.applyDies = new Error("process killed");
        try {
            guard.run("c1", fx, 90);
        } catch (Error expected) {
            // gone
        }
        dev.advance(4_000); // restarted a moment later, same boot
        dev.okFromProbe = 1; // HMDM would answer, but an apply that was cut off is not trusted
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertTrue(o.recovered);
        assertEquals("c1", o.cmdId);
        assertEquals(java.util.Arrays.asList("wifiAdd:{\"ssid\":\"old\"}"), dev.restored);
        assertFalse(store.exists());
        assertTrue(events.types.contains(NetworkGuard.EVENT_RECOVERING));
        assertEquals(NetworkGuard.EVENT_ROLLED_BACK, events.types.get(events.types.size() - 1));
    }

    private void crashWhileVerifying() {
        dev.onProbe = () -> {
            throw new Error("process killed");
        };
        Fx fx = new Fx("wifiAdd");
        fx.refined = "{\"added\":5}";
        try {
            guard.run("c1", fx, 90);
        } catch (Error expected) {
            // gone
        }
        dev.onProbe = null;
        assertEquals(GuardRecord.VERIFYING, store.read().phase);
    }

    @Test
    public void restartInsideTheWindowResumesTheWaitAndKeeps() {
        crashWhileVerifying();
        dev.advance(10_000);
        dev.okFromProbe = 1;
        int before = dev.probes;
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.KEPT, o.verdict);
        assertTrue(o.recovered);
        assertTrue(dev.restored.isEmpty());
        assertEquals(1, dev.probes - before);
        assertFalse(store.exists());
    }

    @Test
    public void restartInsideTheWindowWaitsOnlyForTheTimeLeft() {
        crashWhileVerifying();
        dev.advance(60_000); // 90 s window, about 63 s used
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertTrue(o.recovered);
        assertTrue("waited " + o.waitedMs, o.waitedMs <= 30_000);
        assertEquals(java.util.Arrays.asList("wifiAdd:{\"added\":5}"), dev.restored);
        assertFalse(store.exists());
    }

    @Test
    public void restartAfterTheWindowRestoresWithoutWaiting() {
        crashWhileVerifying();
        dev.advance(200_000);
        dev.okFromProbe = 1;
        int before = dev.probes;
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(0, o.probes);
        assertEquals(1, dev.probes - before); // only the single check after the restore
        assertEquals(1, dev.restored.size());
    }

    @Test
    public void rebootWhileVerifyingRestoresEvenInsideTheWindow() {
        crashWhileVerifying();
        dev.reboot(true);
        dev.okFromProbe = 1;
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(0, o.probes);
        assertEquals(java.util.Arrays.asList("wifiAdd:{\"added\":5}"), dev.restored);
        assertFalse(store.exists());
    }

    @Test
    public void rebootWithoutBootCountIsSeenByUptime() {
        dev.bootCount = -1;
        crashWhileVerifying();
        dev.reboot(false);
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(1, dev.restored.size());
        assertFalse(store.exists());
    }

    @Test
    public void rebootInsideApplyRestoresToo() {
        Fx fx = new Fx("setProxy");
        fx.applyDies = new Error("power cut");
        try {
            guard.run("c1", fx, 90);
        } catch (Error expected) {
            // gone
        }
        dev.reboot(true);
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(java.util.Arrays.asList("setProxy:{\"ssid\":\"old\"}"), dev.restored);
    }

    @Test
    public void clockStepForwardDuringTheCrashShortensTheWindow() {
        crashWhileVerifying();
        dev.now += 3_600_000; // wall clock jumped an hour, uptime did not
        dev.advance(5_000);
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(0, o.probes);
    }

    @Test
    public void clockStepBackDoesNotStretchTheWindow() {
        crashWhileVerifying();
        dev.advance(100_000); // uptime says the window is over
        dev.now -= 3_600_000; // wall clock says there is lots of time
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(0, o.probes);
    }

    // --- a restore that fails -------------------------------------------------------------------------------

    @Test
    public void failedRestoreIsTriedThreeTimesAndKept() {
        dev.restoreFailsLeft = 99;
        Outcome o = guard.run("c1", new Fx("setPrivateDns"), 30);
        assertEquals(Verdict.ROLLBACK_FAILED, o.verdict);
        assertEquals(CommandCode.FAILED, o.verdict.code);
        assertEquals(99 - NetworkGuard.RESTORE_TRIES, dev.restoreFailsLeft);
        GuardRecord r = store.read();
        assertEquals(GuardRecord.RESTORING, r.phase);
        assertEquals(1, r.restoreAttempts);
        assertTrue(events.types.contains(NetworkGuard.EVENT_RESTORE_FAILED));
        assertFalse(events.types.contains(NetworkGuard.EVENT_ROLLED_BACK));
    }

    @Test
    public void failedRestoreIsRetriedAtNextStartAndThenCleared() {
        dev.restoreFailsLeft = 99;
        guard.run("c1", new Fx("setPrivateDns"), 30);
        dev.restoreFailsLeft = 0;
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(1, dev.restored.size());
        assertFalse(store.exists());
    }

    @Test
    public void restoreIsGivenUpAfterTheMaximumNumberOfStarts() {
        dev.restoreFailsLeft = 9999;
        guard.run("c1", new Fx("setPrivateDns"), 30);
        for (int i = 1; i < NetworkGuard.MAX_RESTORE_ATTEMPTS; i++) {
            Outcome o = freshProcess().recover();
            assertEquals(Verdict.ROLLBACK_FAILED, o.verdict);
            assertEquals(i + 1, store.read().restoreAttempts);
        }
        Outcome last = freshProcess().recover();
        assertEquals(Verdict.ROLLBACK_FAILED, last.verdict);
        assertEquals("restore given up", last.detail);
        assertFalse(store.exists());
        assertTrue(events.types.contains(NetworkGuard.EVENT_ABANDONED));
        assertNull(freshProcess().recover());
    }

    @Test
    public void unreadableRecordIsDroppedWithAnErrorEvent() {
        assertTrue(StateFiles.writeAtomic(file, "not json at all"));
        assertNull(guard.recover());
        assertFalse(store.exists());
        assertEquals(java.util.Arrays.asList(NetworkGuard.EVENT_RECORD_LOST), events.types);
    }

    @Test
    public void recordWithAnUnknownPhaseIsNotUsable() {
        assertTrue(StateFiles.writeAtomic(file,
                "{\"v\":1,\"cmdId\":\"c\",\"kind\":\"setProxy\",\"phase\":\"weird\",\"previous\":\"x\"}"));
        assertNull(store.read());
        assertTrue(store.exists());
    }

    @Test
    public void interruptedWaitRestores() {
        dev.interruptOnSleep = true;
        Outcome o = guard.run("c1", new Fx("setProxy"), 90);
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals(1, dev.restored.size());
        assertFalse(store.exists());
        assertTrue(Thread.interrupted()); // the flag is kept for the caller; clear it for the next test
    }

    @Test
    public void eventsNeverCarryRestoreStateOrArguments() {
        Fx fx = new Fx("wifiAdd");
        fx.captured = "{\"ssid\":\"old\"}";
        guard.run("c1", fx, 30);
        for (Map<String, Object> p : events.payloads) {
            assertFalse(p.toString().contains("old"));
        }
    }

    @Test
    public void recordRoundTrips() {
        GuardRecord r = new GuardRecord("id", "setProxy", GuardRecord.VERIFYING, "{\"a\":1}", 90, 1, 2, 3, 4, 5, 6, 2);
        GuardRecord back = GuardRecord.fromJson(r.toJson());
        assertEquals("id", back.cmdId);
        assertEquals("setProxy", back.kind);
        assertEquals(GuardRecord.VERIFYING, back.phase);
        assertEquals("{\"a\":1}", back.previous);
        assertEquals(90, back.verifySeconds);
        assertEquals(2, back.deadlineWallMs);
        assertEquals(3, back.deadlineElapsedMs);
        assertEquals(4, back.bootCount);
        assertEquals(5, back.markerElapsedMs);
        assertEquals(6, back.markerWallMs);
        assertEquals(2, back.restoreAttempts);
    }
}
