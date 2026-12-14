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

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

public class PendingStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File file() {
        return new File(tmp.getRoot(), "pending.json");
    }

    private static PendingStore.Record reboot(String id, long bootCount, long started) {
        return new PendingStore.Record(id, "reboot", "user:1", PendingStore.AWAIT_REBOOT, bootCount, started,
                started + 300);
    }

    @Test
    public void aPendingResultSurvivesARestartAndIsDueAfterTheBoot() {
        assertTrue(new PendingStore(file()).put(reboot("id-1", 41, 1000)));

        PendingStore afterBoot = new PendingStore(file()); // new process after the reboot
        assertEquals(1, afterBoot.all().size());
        List<PendingStore.Due> due = afterBoot.resolve(42, 1100);

        assertEquals(1, due.size());
        assertEquals(CommandCode.OK, due.get(0).result.code);
        assertEquals(42, due.get(0).result.data.get("bootCount").asLong());
        assertEquals(41, due.get(0).result.data.get("previousBootCount").asLong());
        assertEquals("id-1", due.get(0).record.id);
        assertEquals("sent once", 0, new PendingStore(file()).all().size());
    }

    @Test
    public void noBootYetKeepsTheRecord() {
        PendingStore s = new PendingStore(file());
        s.put(reboot("id-1", 41, 1000));
        assertEquals(0, s.resolve(41, 1100).size());
        assertEquals(1, new PendingStore(file()).all().size());
    }

    @Test
    public void noBootBeforeTheDeadlineIsFailed() {
        PendingStore s = new PendingStore(file());
        s.put(reboot("id-1", 41, 1000));
        List<PendingStore.Due> due = s.resolve(41, 1301);
        assertEquals(1, due.size());
        assertEquals(CommandCode.FAILED, due.get(0).result.code);
        assertEquals(0, s.all().size());
    }

    @Test
    public void unknownBootCountWaitsForTheDeadline() {
        PendingStore s = new PendingStore(file());
        s.put(reboot("id-1", -1, 1000));
        assertEquals(0, s.resolve(7, 1100).size());
        assertEquals(CommandCode.FAILED, s.resolve(7, 1400).get(0).result.code);
    }

    @Test
    public void otherEffectsExpireAtTheirDeadline() {
        PendingStore s = new PendingStore(file());
        s.put(new PendingStore.Record("id-2", "restartPlayer", "a", "player", 0, 1000, 1060));
        assertEquals(0, s.resolve(5, 1060).size());
        List<PendingStore.Due> due = s.resolve(5, 1061);
        assertEquals(CommandCode.FAILED, due.get(0).result.code);
    }

    @Test
    public void damagedFileMeansNothingPending() throws Exception {
        Files.write(file().toPath(), "{not json".getBytes("UTF-8"));
        assertEquals(0, new PendingStore(file()).all().size());
        Files.write(file().toPath(), "{\"items\":[{\"id\":1},{\"id\":\"x\",\"cmd\":\"reboot\",\"awaiting\":\"reboot\",\"deadline\":9}]}".getBytes("UTF-8"));
        assertEquals("the good record is kept", 1, new PendingStore(file()).all().size());
    }

    @Test
    public void storeIsBounded() {
        PendingStore s = new PendingStore(file());
        for (int i = 0; i < PendingStore.MAX_RECORDS + 5; i++) {
            s.put(reboot("id-" + i, 1, 1000));
        }
        assertEquals(PendingStore.MAX_RECORDS, s.all().size());
        assertEquals("id-5", s.all().get(0).id);
    }

    @Test
    public void staleRecordsAreDropped() {
        PendingStore s = new PendingStore(file());
        // an effect nobody finishes: due at its deadline as FAILED, so it is removed there
        s.put(new PendingStore.Record("id-4", "y", "a", "player", 0, 1000, 5000));
        assertEquals(1, s.resolve(1, 5001).size());
        assertEquals(0, s.all().size());
    }

    @Test
    public void putFailsWhenTheDiskRefuses() throws Exception {
        File blocker = tmp.newFile("blocker");
        PendingStore s = new PendingStore(new File(blocker, "pending.json"));
        assertEquals(false, s.put(reboot("id-1", 1, 1)));
        assertEquals(0, s.all().size());
    }

    private static PendingStore.Record marked(String id, long bootCount, long markerElapsed, long markerWall) {
        return new PendingStore.Record(id, "reboot", "user:1", PendingStore.AWAIT_REBOOT, bootCount, 1000, 1300,
                markerElapsed, markerWall);
    }

    @Test
    public void rebootIsConfirmedWithoutBootCountByUptime() {
        PendingStore s = new PendingStore(file());
        long wall = 1_700_000_000_000L;
        s.put(marked("id-1", -1, 600_000, wall)); // up 10 min at the marker
        // 90 s later the box is up 40 s: it booted about 50 s after the marker
        List<PendingStore.Due> due = new PendingStore(file()).resolve(
                new BootSnapshot(-1, 40_000, wall + 90_000, "reboot,shell"), 1090);
        assertEquals(1, due.size());
        CommandResult r = due.get(0).result;
        assertEquals(CommandCode.OK, r.code);
        assertTrue(r.data.get("bootCount").isNull());
        assertTrue(r.data.get("previousBootCount").isNull());
        assertEquals("uptime", r.data.get("confirmedBy").asText());
        assertEquals("reboot,shell", r.data.get("bootReason").asText());
        assertEquals(50, r.data.get("downSeconds").asLong());
    }

    @Test
    public void rebootIsConfirmedByBootEpochWhenUptimeIsLarger() {
        PendingStore s = new PendingStore(file());
        long wall = 1_700_000_000_000L;
        s.put(marked("id-1", -1, 20_000, wall)); // up 20 s only
        // later, up 500 s: more than the 20 s at the marker, but the boot epoch moved by 5 minutes
        BootSnapshot now = new BootSnapshot(-1, 500_000, wall + 800_000, null);
        List<PendingStore.Due> due = s.resolve(now, 1100);
        assertEquals(1, due.size());
        assertEquals("bootEpoch", due.get(0).result.data.get("confirmedBy").asText());
        assertTrue(due.get(0).result.data.get("bootReason").isNull());
        assertEquals(300, due.get(0).result.data.get("downSeconds").asLong());
    }

    @Test
    public void sameBootIsNotConfirmedWithoutBootCount() {
        PendingStore s = new PendingStore(file());
        long wall = 1_700_000_000_000L;
        s.put(marked("id-1", -1, 600_000, wall));
        // 20 s later, same boot (epoch equal within a second)
        assertEquals(0, s.resolve(new BootSnapshot(-1, 620_500, wall + 20_000, null), 1020).size());
        assertEquals(1, s.all().size());
    }

    @Test
    public void wallClockStepInsideOneBootDoesNotConfirmAReboot() {
        PendingStore s = new PendingStore(file());
        long wall = 1_700_000_000_000L;
        s.put(marked("id-1", 41, 600_000, wall));
        // same boot count, uptime grew, the wall clock stepped by +2 h (first NTP sync): not a reboot
        assertEquals(0, s.resolve(new BootSnapshot(41, 660_000, wall + 60_000 + 2 * 3_600_000L, null), 1060).size());
        assertEquals(1, s.all().size());
    }

    @Test
    public void bootCountStillWinsAndNoBootIsFailedWithNullCount() {
        PendingStore s = new PendingStore(file());
        long wall = 1_700_000_000_000L;
        s.put(marked("id-1", 41, 600_000, wall));
        CommandResult r = s.resolve(new BootSnapshot(42, 10_000, wall + 60_000, null), 1060).get(0).result;
        assertEquals("bootCount", r.data.get("confirmedBy").asText());
        assertEquals(42, r.data.get("bootCount").asLong());

        s.put(marked("id-2", -1, 600_000, wall));
        CommandResult f = s.resolve(new BootSnapshot(-1, 700_000, wall + 100_000, null), 1301).get(0).result;
        assertEquals(CommandCode.FAILED, f.code);
        assertTrue(f.data.get("bootCount").isNull());
    }

    @Test
    public void markerSurvivesARestart() {
        new PendingStore(file()).put(marked("id-1", -1, 600_000, 1_700_000_000_000L));
        PendingStore.Record r = new PendingStore(file()).all().get(0);
        assertEquals(600_000, r.markerElapsedMs);
        assertEquals(1_700_000_000_000L, r.markerWallMs);
    }

    @Test
    public void viaSurvivesARestartAndOldRecordsAreFromAPush() {
        new PendingStore(file()).put(new PendingStore.Record("id-1", "reboot", "a", PendingStore.AWAIT_REBOOT, 1, 1000,
                1300, -1, 0, "localApi"));
        assertEquals("localApi", new PendingStore(file()).all().get(0).via);
        assertEquals("push", reboot("id-2", 1, 1000).via);
        assertEquals("push", new PendingStore.Record("i", "reboot", "a", "x", 0, 0, 1, -1, 0, null).via);
    }

    @Test
    public void aRebootRecordPastItsDeadlineDoesNotBlockANewReboot() {
        PendingStore s = new PendingStore(file());
        s.put(reboot("id-1", 41, 1000)); // deadline 1300
        assertTrue(PendingStore.hasLiveReboot(s.all(), 1300));
        assertFalse(PendingStore.hasLiveReboot(s.all(), 1301));
        s.put(new PendingStore.Record("id-2", "restartPlayer", "u", "player", 0, 1000, 1300));
        assertFalse("another kind of wait is no reboot", PendingStore.hasLiveReboot(
                java.util.Collections.singletonList(s.all().get(1)), 1100));
    }

    @Test
    public void theDeadlineCheckResolvesOnlyTheAskedKindAsFailed() {
        PendingStore s = new PendingStore(file());
        s.put(reboot("id-1", 41, 1000));
        s.put(new PendingStore.Record("id-2", "wifiAdd", "u", "guard", 0, 1000, 1300));
        List<PendingStore.Due> due = s.resolve(BootSnapshot.countOnly(41), 1400, PendingStore.AWAIT_REBOOT);
        assertEquals(1, due.size());
        assertEquals("id-1", due.get(0).record.id);
        assertEquals(CommandCode.FAILED, due.get(0).result.code);
        assertEquals("the other kind has its own finisher", 1, s.all().size());
        assertEquals("id-2", s.all().get(0).id);
    }

    @Test
    public void aHeldRecordIsLeftAloneEvenPastItsDeadline() {
        PendingStore s = new PendingStore(file());
        s.put(new PendingStore.Record("net-1", "setProxy", "user:1", "netguard", 0, 1000, 1200));
        s.put(reboot("id-2", 41, 1000));
        s.setHold(r -> "netguard".equals(r.awaiting));
        List<PendingStore.Due> due = s.resolve(41, 100000);
        assertEquals(1, due.size());
        assertEquals("id-2", due.get(0).record.id);
        assertEquals("the held record stays", 1, s.all().size());
        assertEquals("net-1", s.all().get(0).id);

        s.setHold(null); // the guard record is gone: the generic resolver reports it as lost
        due = s.resolve(41, 100001);
        assertEquals(1, due.size());
        assertEquals(CommandCode.FAILED, due.get(0).result.code);
    }
}
