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
}
