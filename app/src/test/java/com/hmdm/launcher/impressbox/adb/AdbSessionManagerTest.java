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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandResult;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class AdbSessionManagerTest {

    private static final long T0 = 1_800_000_000_000L;
    private static final long MIN = 60_000L;
    private static final long H = 60 * MIN;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** One device: the clock, the boot, ADB state and what the manager asked of it. */
    private static final class Fake implements AdbSessionManager.Device {
        long now = T0;
        long elapsed = 100_000;
        long bootCount = 41;
        boolean adbEnabledAfterApply = true;
        boolean listening = true;
        boolean wireless = false;
        final List<Long> applied = new ArrayList<>();
        final List<Long> scheduled = new ArrayList<>();
        int waits;
        /** What happened, in order: "apply", "observeWait", "afterAdbd". */
        final List<String> calls = new ArrayList<>();
        boolean fenceDone = true;

        @Override
        public boolean afterAdbd() {
            calls.add("afterAdbd");
            return fenceDone;
        }

        @Override
        public void applySession(long expiresAtMs) {
            calls.add("apply");
            applied.add(expiresAtMs);
        }

        @Override
        public AdbSessionManager.Observation observe(boolean waitForPort) {
            if (waitForPort) {
                waits++;
                calls.add("observeWait");
            }
            return new AdbSessionManager.Observation(adbEnabledAfterApply, listening, wireless, "proc");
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
        public void scheduleCheck(long delayMs) {
            scheduled.add(delayMs);
        }

        void advance(long ms) {
            now += ms;
            elapsed += ms;
        }

        /** The device rebooted: new boot count, short uptime, the wall clock went on. */
        void reboot(long downMs) {
            bootCount++;
            now += downMs;
            elapsed = 20_000;
        }
    }

    private static final class Event {
        final String type;
        final String severity;
        final String message;
        final Map<String, Object> payload;

        Event(String type, String severity, String message, Map<String, Object> payload) {
            this.type = type;
            this.severity = severity;
            this.message = message;
            this.payload = payload;
        }
    }

    private Fake dev;
    private final List<Event> events = new ArrayList<>();
    private AdbSessionManager mgr;

    @Before
    public void setUp() {
        dev = new Fake();
        mgr = newManager();
    }

    /** A new process: same files, fresh memory. */
    private AdbSessionManager newManager() {
        return new AdbSessionManager(new AdbSessionStore(new File(tmp.getRoot(), "session.json")),
                new HmdmContactStore(new File(tmp.getRoot(), "contact.txt")), dev,
                (type, severity, message, payload) -> events.add(new Event(type, severity, message, payload)));
    }

    private CommandResult open(String id, String actor, int minutes) {
        return mgr.handle(id, actor, minutes, "on", "on_demand");
    }

    private Event last(String type) {
        for (int i = events.size() - 1; i >= 0; i--) {
            if (events.get(i).type.equals(type)) {
                return events.get(i);
            }
        }
        return null;
    }

    // ---- open

    @Test
    public void onDemandOpensForTheMinutesAndAnswersWithTheState() {
        CommandResult r = open("c1", "jump:anna", 30);
        assertEquals(CommandCode.OK, r.code);
        assertEquals(T0 + 30 * MIN, mgr.activeExpiryMs());
        assertEquals(T0 / 1000 + 1800, r.data.get("expiresAt").asLong());
        assertEquals("on_demand", r.data.get("adbMode").asText());
        assertTrue(r.data.get("adbEnabled").asBoolean());
        assertTrue("jump host may adb connect", r.data.get("tcpListening").asBoolean());
        assertEquals(5555, r.data.get("tcpPort").asInt());
        assertFalse(r.data.get("extended").asBoolean());
        assertEquals(30, r.data.get("minutes").asInt());
        assertEquals("the keeper was told", T0 + 30 * MIN, (long) dev.applied.get(0));
        assertEquals(1, dev.waits);
        assertEquals("expiry check scheduled", 30 * MIN, (long) dev.scheduled.get(0));
    }

    @Test
    public void openReportsWhenAdbdDoesNotListenOn5555() {
        dev.listening = false;
        CommandResult r = open("c1", "jump:anna", 5);
        assertEquals("still OK: the session is open, only the port is not", CommandCode.OK, r.code);
        assertFalse(r.data.get("tcpListening").asBoolean());
        assertEquals(0, r.data.get("tcpPort").asInt());
        assertTrue(r.message.contains("does not listen"));
        assertEquals(0, last("launcher.adb.session.opened").payload.get("tcpPort"));
    }

    @Test
    public void theFenceRunsAfterAdbdIsObservedListeningAndBeforeTheReport() {
        open("c1", "jump:anna", 30);
        assertEquals(java.util.Arrays.asList("apply", "observeWait", "afterAdbd"), dev.calls);
        assertFalse(last("launcher.adb.session.opened").payload.containsKey("fence"));
    }

    @Test
    public void aFenceThatIsNotDoneReportsThePendingStateInEventAndAnswer() {
        dev.fenceDone = false;
        CommandResult r = open("c1", "jump:anna", 30);
        assertEquals(CommandCode.OK, r.code);
        assertEquals("pending", r.data.get("fence").asText());
        assertEquals("pending", last("launcher.adb.session.opened").payload.get("fence"));
    }

    @Test
    public void noFenceRunWhenAdbCouldNotBeTurnedOnOrOnClose() {
        dev.adbEnabledAfterApply = false;
        open("c1", "jump:anna", 5);
        assertFalse(dev.calls.contains("afterAdbd"));
        dev.adbEnabledAfterApply = true;
        open("c2", "jump:anna", 5);
        dev.calls.clear();
        mgr.handle("c3", "jump:anna", 0, "on", "on_demand");
        assertFalse(dev.calls.contains("afterAdbd"));
    }

    @Test
    public void openEmitsOneEventWithActorAndCmdId() {
        open("c1", "jump:anna", 30);
        assertEquals(1, events.size());
        Event e = events.get(0);
        assertEquals("launcher.adb.session.opened", e.type);
        assertEquals("info", e.severity);
        assertEquals("c1", e.payload.get("cmdId"));
        assertEquals("jump:anna", e.payload.get("actor"));
        assertEquals(30, e.payload.get("minutes"));
        assertEquals(T0 / 1000 + 1800, e.payload.get("expiresAt"));
        assertEquals(false, e.payload.get("extended"));
        assertTrue(e.message.contains("jump:anna"));
    }

    @Test
    public void aSecondOpenMovesTheExpiryOfTheSameSession() {
        open("c1", "jump:anna", 30);
        dev.advance(10 * MIN);
        CommandResult r = open("c2", "agent:bot", 60);
        assertEquals(CommandCode.OK, r.code);
        assertTrue(r.data.get("extended").asBoolean());
        assertEquals(dev.now + 60 * MIN, mgr.activeExpiryMs());
        Event e = last("launcher.adb.session.opened");
        assertEquals(true, e.payload.get("extended"));
        assertEquals("jump:anna", e.payload.get("openedBy"));
        assertEquals("c2", e.payload.get("cmdId"));
        // the close later names the one who opened it
        dev.advance(MIN);
        mgr.handle("c3", "jump:anna", 0, "on", "on_demand");
        Event c = last("launcher.adb.session.closed");
        assertEquals("c1", c.payload.get("cmdId"));
        assertEquals("jump:anna", c.payload.get("actor"));
    }

    @Test
    public void openIsRefusedWithoutRemoteShellAndInOffAndAnswersOkInKeep() {
        CommandResult noShell = mgr.handle("c1", "a", 30, null, "on_demand");
        assertEquals(CommandCode.MANAGED_BY_CONFIG, noShell.code);
        assertEquals(CommandCode.MANAGED_BY_CONFIG, mgr.handle("c1", "a", 30, "off", "on_demand").code);
        assertEquals(CommandCode.REFUSED, mgr.handle("c1", "a", 30, "on", "off").code);
        CommandResult keep = mgr.handle("c1", "a", 30, "on", "keep");
        assertEquals(CommandCode.OK, keep.code);
        assertTrue(keep.data.get("alwaysOn").asBoolean());
        assertEquals("keep", keep.data.get("adbMode").asText());
        assertFalse("no expiry in keep", keep.data.has("expiresAt"));
        assertEquals("an absent adb_mode is keep", CommandCode.OK, mgr.handle("c1", "a", 30, "on", null).code);
        assertEquals(0, mgr.activeExpiryMs());
        assertTrue("nothing was opened, nothing reported", events.isEmpty());
        assertTrue(dev.applied.isEmpty());
    }

    @Test
    public void openFailsAndRollsBackWhenAdbCannotBeTurnedOn() {
        dev.adbEnabledAfterApply = false;
        CommandResult r = open("c1", "a", 30);
        assertEquals(CommandCode.FAILED, r.code);
        assertEquals(0, mgr.activeExpiryMs());
        assertEquals("the keeper was told to end it again", 0L, (long) dev.applied.get(dev.applied.size() - 1));
        assertNull(new AdbSessionStore(new File(tmp.getRoot(), "session.json")).load());
        assertTrue(events.isEmpty());
    }

    @Test
    public void aFailedProlongKeepsTheOldSession() {
        open("c1", "a", 30);
        long expiry = mgr.activeExpiryMs();
        dev.adbEnabledAfterApply = false;
        assertEquals(CommandCode.FAILED, open("c2", "b", 60).code);
        assertEquals(expiry, mgr.activeExpiryMs());
        assertEquals(expiry, new AdbSessionStore(new File(tmp.getRoot(), "session.json")).load().expiresAtMs);
    }

    @Test
    public void noSessionIsOpenedThatCannotBeKeptOnDisk() throws Exception {
        File blocker = new File(tmp.getRoot(), "blocked");
        assertTrue(blocker.createNewFile());
        AdbSessionManager m = new AdbSessionManager(new AdbSessionStore(new File(blocker, "session.json")),
                new HmdmContactStore(new File(tmp.getRoot(), "contact.txt")), dev, (a, b, c, d) -> events.add(null));
        CommandResult r = m.handle("c1", "a", 30, "on", "on_demand");
        assertEquals(CommandCode.FAILED, r.code);
        assertEquals(0, m.activeExpiryMs());
        assertTrue(events.isEmpty());
        assertTrue(dev.applied.isEmpty());
    }

    // ---- close by command

    @Test
    public void closeEndsTheSessionAndReportsWhoAskedAndWhichCommand() {
        open("c1", "jump:anna", 30);
        dev.advance(5 * MIN);
        events.clear();
        CommandResult r = mgr.handle("c9", "jump:anna", 0, "on", "on_demand");
        assertEquals(CommandCode.OK, r.code);
        assertEquals(0, mgr.activeExpiryMs());
        assertEquals(0L, (long) dev.applied.get(dev.applied.size() - 1));
        assertNull(new AdbSessionStore(new File(tmp.getRoot(), "session.json")).load());
        Event e = events.get(0);
        assertEquals("launcher.adb.session.closed", e.type);
        assertEquals("command", e.payload.get("reason"));
        assertEquals("jump:anna", e.payload.get("closedBy"));
        assertEquals("c9", e.payload.get("closeCmdId"));
        assertEquals("c1", e.payload.get("cmdId"));
        assertEquals(300L, e.payload.get("durationSec"));
        assertEquals(T0 / 1000, e.payload.get("openedAt"));
    }

    @Test
    public void closeStillWorksAfterTheConfigurationSwitchedRemoteShellOff() {
        open("c1", "a", 30);
        assertEquals(CommandCode.OK, mgr.handle("c2", "a", 0, "off", "on_demand").code);
        assertEquals(0, mgr.activeExpiryMs());
        assertEquals("command", last("launcher.adb.session.closed").payload.get("reason"));
    }

    @Test
    public void closeWithNothingOpenIsOkAndSilent() {
        CommandResult r = mgr.handle("c1", "a", 0, "on", "on_demand");
        assertEquals(CommandCode.OK, r.code);
        assertTrue(r.message.contains("no ADB session"));
        assertTrue(events.isEmpty());
        assertEquals(CommandCode.REFUSED, mgr.handle("c1", "a", 0, "on", "off").code);
        assertEquals(CommandCode.OK, mgr.handle("c1", "a", 0, "on", "keep").code);
    }

    // ---- expiry

    @Test
    public void theSessionEndsAtExpiryWithAnExpiredEvent() {
        open("c1", "jump:anna", 30);
        events.clear();
        dev.advance(29 * MIN);
        assertFalse(mgr.tick("on_demand", "on"));
        assertEquals("rescheduled for the rest", MIN, (long) dev.scheduled.get(dev.scheduled.size() - 1));
        dev.advance(MIN);
        assertTrue(mgr.tick("on_demand", "on"));
        assertEquals(0, mgr.activeExpiryMs());
        assertEquals(0L, (long) dev.applied.get(dev.applied.size() - 1));
        Event e = events.get(0);
        assertEquals("expired", e.payload.get("reason"));
        assertEquals(1800L, e.payload.get("durationSec"));
        assertFalse(e.payload.containsKey("closedBy"));
        assertEquals("jump:anna", e.payload.get("actor"));
        assertNull(new AdbSessionStore(new File(tmp.getRoot(), "session.json")).load());
        assertFalse("nothing more to end", mgr.tick("on_demand", "on"));
        assertEquals(1, events.size());
    }

    @Test
    public void aClockStepBackCannotKeepTheSessionPastItsUptime() {
        open("c1", "a", 30);
        dev.now -= 5 * H; // wall clock stepped back
        dev.elapsed += 30 * MIN;
        assertTrue(mgr.tick("on_demand", "on"));
        assertEquals("expired", last("launcher.adb.session.closed").payload.get("reason"));
    }

    @Test
    public void changingTheModeOrSwitchingRemoteShellOffEndsTheSession() {
        for (String[] cfg : new String[][]{{"keep", "on"}, {"off", "on"}, {"on_demand", "off"}, {"on_demand", null},
                {null, "on"}}) {
            events.clear();
            open("c1", "a", 30);
            assertTrue(cfg[0] + "/" + cfg[1], mgr.tick(cfg[0], cfg[1]));
            assertEquals("modeChanged", last("launcher.adb.session.closed").payload.get("reason"));
            assertEquals(0, mgr.activeExpiryMs());
        }
    }

    // ---- restart and boot

    @Test
    public void aLauncherRestartKeepsTheSessionUntilExpiry() {
        open("c1", "jump:anna", 30);
        events.clear();
        dev.advance(10 * MIN); // the launcher was away, the device kept running
        AdbSessionManager again = newManager();
        assertFalse(again.isRestored());
        again.restore();
        assertTrue(again.isRestored());
        assertEquals(T0 + 30 * MIN, again.activeExpiryMs());
        assertTrue("no event: nothing ended", events.isEmpty());
        assertEquals("check scheduled for the rest", 20 * MIN, (long) dev.scheduled.get(dev.scheduled.size() - 1));
        // and it still ends on time, in the new process
        dev.advance(20 * MIN);
        assertTrue(again.tick("on_demand", "on"));
        assertEquals("expired", last("launcher.adb.session.closed").payload.get("reason"));
    }

    @Test
    public void aDeviceBootClosesTheSessionWithoutADuration() {
        open("c1", "jump:anna", 60);
        events.clear();
        dev.reboot(2 * MIN); // boot count went up
        AdbSessionManager again = newManager();
        again.restore();
        assertEquals(0, again.activeExpiryMs());
        Event e = events.get(0);
        assertEquals("launcher.adb.session.closed", e.type);
        assertEquals("boot", e.payload.get("reason"));
        assertEquals("c1", e.payload.get("cmdId"));
        assertEquals("jump:anna", e.payload.get("actor"));
        assertFalse(e.payload.containsKey("durationSec"));
        assertNull(new AdbSessionStore(new File(tmp.getRoot(), "session.json")).load());
        assertEquals("the keeper is told so it closes ADB", 0L, (long) dev.applied.get(dev.applied.size() - 1));
    }

    @Test
    public void aBootIsSeenWithoutABootCountToo() {
        dev.bootCount = -1;
        open("c1", "a", 60);
        events.clear();
        dev.reboot(5 * MIN); // bootCount stays unknown (-1 + 1 = 0 is set by reboot(): put it back)
        dev.bootCount = -1;
        AdbSessionManager again = newManager();
        again.restore();
        assertEquals(0, again.activeExpiryMs());
        assertEquals("boot", last("launcher.adb.session.closed").payload.get("reason"));
    }

    @Test
    public void aSessionThatEndedWhileTheLauncherWasAwayIsReportedAsExpired() {
        open("c1", "a", 30);
        events.clear();
        dev.advance(45 * MIN);
        AdbSessionManager again = newManager();
        again.restore();
        assertEquals(0, again.activeExpiryMs());
        Event e = events.get(0);
        assertEquals("expired", e.payload.get("reason"));
        assertEquals(1800L, e.payload.get("durationSec"));
    }

    @Test
    public void restoreWithoutASessionDoesNothing() {
        AdbSessionManager again = newManager();
        again.restore();
        assertTrue(again.isRestored());
        assertEquals(0, again.activeExpiryMs());
        assertTrue(events.isEmpty());
        assertTrue(dev.applied.isEmpty());
    }

    // ---- dead-man

    @Test
    public void deadManOpensAfterSixHoursOfSilenceWithAFailedAttemptAndEndsWhenHmdmAnswers() {
        assertFalse("clock starts now", mgr.deadMan("on_demand", "on"));
        mgr.hmdmFailed();
        dev.advance(5 * H + 59 * MIN);
        assertFalse(mgr.deadMan("on_demand", "on"));
        assertTrue(events.isEmpty());
        dev.advance(2 * MIN);
        assertTrue(mgr.deadMan("on_demand", "on"));
        assertTrue("still active, reported once", mgr.deadMan("on_demand", "on"));
        assertEquals(1, events.size());
        Event on = events.get(0);
        assertEquals("launcher.adb.state", on.type);
        assertEquals("warn", on.severity);
        assertEquals("deadman", on.payload.get("reason"));
        assertEquals("on_demand", on.payload.get("adbMode"));
        assertTrue((Long) on.payload.get("silentSec") >= 6 * 3600);

        assertTrue("the keeper must look again: the rule was holding ADB open", mgr.hmdmAnswered());
        assertFalse(mgr.deadMan("on_demand", "on"));
        assertEquals(2, events.size());
        assertEquals("deadmanEnd", events.get(1).payload.get("reason"));
        assertEquals("info", events.get(1).severity);
        assertFalse("nothing to undo after a plain answer", mgr.hmdmAnswered());
    }

    @Test
    public void silenceWithoutAFailedAttemptNeverOpensAdb() {
        mgr.deadMan("on_demand", "on");
        dev.advance(30 * H);
        assertFalse(mgr.deadMan("on_demand", "on"));
        mgr.hmdmFailed();
        assertTrue(mgr.deadMan("on_demand", "on"));
        mgr.hmdmAnswered();
        dev.advance(30 * H);
        assertFalse("the answer cleared the failures and restarted the clock", mgr.deadMan("on_demand", "on"));
    }

    @Test
    public void aLongPowerOffIsNoSilence() {
        mgr.hmdmAnswered();
        mgr.hmdmFailed();
        dev.advance(7 * H);
        dev.reboot(14 * H); // shop closed, power cut for 14 hours, the clock went on
        mgr = newManager();
        mgr.hmdmFailed(); // first attempt after the boot fails
        dev.advance(5 * MIN);
        assertFalse("5 minutes of uptime", mgr.deadMan("on_demand", "on"));
        assertTrue(events.isEmpty());
        dev.advance(6 * H);
        assertTrue("6 hours of this boot without an answer", mgr.deadMan("on_demand", "on"));
    }

    @Test
    public void deadManIsOffByDefaultAndOnlyForOnDemand() {
        mgr.deadMan("on_demand", "on"); // start the clock
        mgr.hmdmFailed();
        dev.advance(30 * H);
        assertFalse("setting absent", mgr.deadMan("on_demand", null));
        assertFalse("setting off", mgr.deadMan("on_demand", "off"));
        assertFalse("keep", mgr.deadMan("keep", "on"));
        assertFalse("off", mgr.deadMan("off", "on"));
        assertTrue(events.isEmpty());
        assertTrue(mgr.deadMan("on_demand", "on"));
    }

    @Test
    public void deadManSurvivesALauncherRestartInsideTheSameBoot() {
        mgr.hmdmAnswered();
        dev.advance(7 * H);
        AdbSessionManager again = newManager(); // same files, fresh memory, same boot
        again.hmdmFailed();
        assertTrue("silent for 7 hours of this boot", again.deadMan("on_demand", "on"));
    }

    @Test
    public void aTouchedContactKeepsTheRuleAwayAcrossManyAnswers() {
        mgr.hmdmAnswered();
        for (int i = 0; i < 20; i++) {
            dev.advance(3 * H);
            mgr.hmdmFailed();
            mgr.hmdmAnswered();
            assertFalse(mgr.deadMan("on_demand", "on"));
        }
        assertTrue(events.isEmpty());
    }
}
