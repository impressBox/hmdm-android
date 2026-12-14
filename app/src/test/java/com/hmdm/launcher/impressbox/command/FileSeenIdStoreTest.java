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
import java.util.UUID;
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

    @Test
    public void secondAddOfTheSameIdIsRefused() {
        FileSeenIdStore s = new FileSeenIdStore(file());
        assertTrue(s.addIfAbsent("11111111-1111-4111-8111-111111111111"));
        assertFalse(s.addIfAbsent("11111111-1111-4111-8111-111111111111"));
    }

    @Test
    public void idsSurviveARestart() {
        new FileSeenIdStore(file()).addIfAbsent("aaaa-1");
        FileSeenIdStore after = new FileSeenIdStore(file());
        assertFalse(after.addIfAbsent("aaaa-1"));
        assertTrue(after.addIfAbsent("aaaa-2"));
    }

    @Test
    public void storeIsBoundedAndDropsTheOldestFirst() {
        FileSeenIdStore s = new FileSeenIdStore(file(), 3);
        for (int i = 1; i <= 5; i++) {
            assertTrue(s.addIfAbsent("id-" + i));
        }
        assertEquals(3, s.size());
        FileSeenIdStore after = new FileSeenIdStore(file(), 3);
        assertEquals(3, after.size());
        assertTrue("oldest was dropped", after.addIfAbsent("id-1"));
        assertFalse("newest is kept", after.addIfAbsent("id-5"));
    }

    @Test
    public void fileOnDiskStaysWithinTheBound() throws Exception {
        FileSeenIdStore s = new FileSeenIdStore(file(), FileSeenIdStore.DEFAULT_CAPACITY);
        for (int i = 0; i < 600; i++) {
            s.addIfAbsent(UUID.randomUUID().toString());
        }
        assertEquals(500, Files.readAllLines(file().toPath()).size());
    }

    @Test
    public void damagedFileIsAnEmptyListOrKeepsGoodLines() throws Exception {
        Files.write(file().toPath(), "good-1\n\u0000\u0001 junk with spaces\n\n{\"x\":1}\ngood-2\n".getBytes("UTF-8"));
        FileSeenIdStore s = new FileSeenIdStore(file());
        assertEquals(2, s.size());
        assertFalse(s.addIfAbsent("good-2"));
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
        assertFalse(s.addIfAbsent("id-1"));
        assertEquals(0, s.size());
    }

    @Test
    public void refusesBadIds() {
        FileSeenIdStore s = new FileSeenIdStore(file());
        assertFalse(s.addIfAbsent(null));
        assertFalse(s.addIfAbsent(""));
        assertFalse(s.addIfAbsent("a b"));
        assertFalse(s.addIfAbsent("a\nb"));
    }

    @Test
    public void manyThreadsAddingOneIdGetExactlyOneTrue() throws Exception {
        final FileSeenIdStore s = new FileSeenIdStore(file());
        int n = 16;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        final CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return s.addIfAbsent("33333333-3333-4333-8333-333333333333");
            }));
        }
        go.countDown();
        int wins = 0;
        for (Future<Boolean> f : results) {
            if (f.get()) {
                wins++;
            }
        }
        pool.shutdown();
        assertEquals(1, wins);
        assertEquals(1, new FileSeenIdStore(file()).size());
    }
}
