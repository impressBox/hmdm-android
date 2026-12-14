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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.ArrayList;
import java.util.List;

public class FileSeenIdStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File file() {
        return new File(tmp.getRoot(), "seen.txt");
    }

    private static final long NOW = 1_797_206_460L;
    private static final String ID1 = "11111111-1111-4111-8111-111111111111";

    private static SeenIdStore.Add add(SeenIdStore s, String id) {
        return s.add(id, NOW - 60, NOW + 540, NOW);
    }

    @Test
    public void secondAddOfTheSameIdIsRefused() {
        FileSeenIdStore s = new FileSeenIdStore(file());
        assertEquals(SeenIdStore.Add.ADDED, add(s, ID1));
        assertEquals(SeenIdStore.Add.DUPLICATE, add(s, ID1));
    }

    @Test
    public void idsAndTheMarkSurviveARestart() {
        add(new FileSeenIdStore(file()), "aaaa-1");
        FileSeenIdStore after = new FileSeenIdStore(file());
        assertEquals(SeenIdStore.Add.DUPLICATE, add(after, "aaaa-1"));
        assertEquals(SeenIdStore.Add.ADDED, add(after, "aaaa-2"));
        assertEquals(NOW - 60, after.iatMark());
        assertEquals(NOW - 60, new FileSeenIdStore(file()).iatMark());
    }

    @Test
    public void aLiveIdIsNeverForgottenToMakeRoom() {
        FileSeenIdStore s = new FileSeenIdStore(file(), 3);
        for (int i = 1; i <= 3; i++) {
            assertEquals(SeenIdStore.Add.ADDED, add(s, "id-" + i));
        }
        assertEquals(SeenIdStore.Add.FULL, add(s, "id-4"));
        assertEquals(3, s.size());
        FileSeenIdStore after = new FileSeenIdStore(file(), 3);
        assertEquals(3, after.size());
        assertEquals(SeenIdStore.Add.DUPLICATE, add(after, "id-1"));
        assertEquals(SeenIdStore.Add.FULL, add(after, "id-4"));
    }

    @Test
    public void idsAreForgottenOnlyAfterTheirExpiryByTheServerClock() {
        FileSeenIdStore s = new FileSeenIdStore(file(), 2);
        s.add("id-1", NOW - 60, NOW + 540, NOW);
        s.add("id-2", NOW - 60, NOW + 540, NOW);
        long edge = NOW + 540 + CommandVerifier.CLOCK_SKEW_SECONDS;
        assertEquals(SeenIdStore.Add.FULL, s.add("id-3", NOW, NOW + 600, edge));
        assertEquals(SeenIdStore.Add.ADDED, s.add("id-3", NOW, NOW + 600, edge + 1));
        assertEquals(1, s.size());
        assertEquals(1, new FileSeenIdStore(file(), 2).size());
    }

    @Test
    public void theMarkOutlivesTheIdsItCameFrom() {
        FileSeenIdStore s = new FileSeenIdStore(file(), 2);
        s.add("id-1", NOW - 60, NOW + 540, NOW);
        s.add("id-2", NOW + 5000, NOW + 5600, NOW + 5000 + 2 * 3600);
        FileSeenIdStore after = new FileSeenIdStore(file(), 5);
        assertEquals(NOW + 5000, after.iatMark());
        assertEquals(SeenIdStore.Add.ADDED, after.add("id-9", NOW - 60, NOW + 540, NOW + 5000 + 7200));
        assertEquals("the mark never goes down", NOW + 5000, new FileSeenIdStore(file(), 5).iatMark());
    }

    @Test
    public void oldFormatLinesAreKeptForOneMaxLifetimeFromTheFirstAdd() throws Exception {
        Files.write(file().toPath(), "good-1\ngood-2\n".getBytes("UTF-8"));
        FileSeenIdStore s = new FileSeenIdStore(file());
        assertEquals(2, s.size());
        assertEquals(SeenIdStore.Add.DUPLICATE, add(s, "good-1"));
        long edge = NOW + CommandVerifier.MAX_LIFETIME_SECONDS + CommandVerifier.CLOCK_SKEW_SECONDS
                + CommandVerifier.CLOCK_SKEW_SECONDS;
        assertEquals(SeenIdStore.Add.DUPLICATE, s.add("good-2", NOW, NOW + 60, edge));
        assertEquals(SeenIdStore.Add.ADDED, s.add("good-2", NOW, NOW + 60, edge + 1));
    }

    @Test
    public void damagedFileIsAnEmptyListOrKeepsGoodLines() throws Exception {
        Files.write(file().toPath(),
                "good-1\t1797207000\n\u0000\u0001 junk with spaces\n\n{\"x\":1}\ngood-2\tnot-a-number\n#iatMark\tzzz\n"
                        .getBytes("UTF-8"));
        FileSeenIdStore s = new FileSeenIdStore(file());
        assertEquals(2, s.size());
        assertEquals(0, s.iatMark());
        assertEquals(SeenIdStore.Add.DUPLICATE, add(s, "good-2"));
    }

    @Test
    public void aMarkOutsideTheYearsOfTheContractIsIgnored() throws Exception {
        Files.write(file().toPath(), ("#iatMark\t" + Long.MAX_VALUE + "\n").getBytes("UTF-8"));
        assertEquals(0, new FileSeenIdStore(file()).iatMark());
    }

    @Test
    public void unreadableFileIsEmpty() throws Exception {
        assertTrue(file().mkdir()); // a directory where the file should be
        assertEquals(0, new FileSeenIdStore(file()).size());
    }

    @Test
    public void refusesTheIdWhenItCannotBeWritten() throws Exception {
        File blocker = tmp.newFile("blocker");
        FileSeenIdStore s = new FileSeenIdStore(new File(blocker, "seen.txt"));
        assertEquals(SeenIdStore.Add.UNSAVED, add(s, "id-1"));
        assertEquals(0, s.size());
        assertEquals(0, s.iatMark());
    }

    @Test
    public void refusesBadIds() {
        FileSeenIdStore s = new FileSeenIdStore(file());
        assertEquals(SeenIdStore.Add.UNSAVED, add(s, null));
        assertEquals(SeenIdStore.Add.UNSAVED, add(s, ""));
        assertEquals(SeenIdStore.Add.UNSAVED, add(s, "a b"));
        assertEquals(SeenIdStore.Add.UNSAVED, add(s, "a\nb"));
    }

    @Test
    public void manyThreadsAddingOneIdGetExactlyOneTrue() throws Exception {
        final FileSeenIdStore s = new FileSeenIdStore(file());
        int n = 16;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        final CountDownLatch go = new CountDownLatch(1);
        List<Future<SeenIdStore.Add>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return s.add("33333333-3333-4333-8333-333333333333", NOW - 60, NOW + 540, NOW);
            }));
        }
        go.countDown();
        int wins = 0;
        for (Future<SeenIdStore.Add> f : results) {
            if (f.get() == SeenIdStore.Add.ADDED) {
                wins++;
            }
        }
        pool.shutdown();
        assertEquals(1, wins);
        assertEquals(1, new FileSeenIdStore(file()).size());
    }
}
