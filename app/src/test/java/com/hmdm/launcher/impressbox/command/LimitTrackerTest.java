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

public class LimitTrackerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File file() throws Exception {
        return new File(tmp.getRoot(), "limits.txt");
    }

    @Test
    public void rebootAllowsThreePerDayThenSaysWhenItFrees() throws Exception {
        LimitTracker t = new LimitTracker(file());
        assertEquals(0, t.tryAcquire("reboot", 1000));
        assertEquals(0, t.tryAcquire("reboot", 2000));
        assertEquals(0, t.tryAcquire("reboot", 3000));
        // the first run (1000) leaves the 86400 s window at 87400
        assertEquals(87400 - 4000, t.tryAcquire("reboot", 4000));
        assertEquals(0, t.tryAcquire("reboot", 87401));
    }

    @Test
    public void limitsAreCountedPerCommand() throws Exception {
        LimitTracker t = new LimitTracker(file());
        for (int i = 0; i < 3; i++) {
            assertEquals(0, t.tryAcquire("reboot", 100 + i));
        }
        assertTrue(t.tryAcquire("reboot", 200) > 0);
        assertEquals(0, t.tryAcquire("getStatus", 200));
    }

    @Test
    public void countersSurviveARestart() throws Exception {
        LimitTracker t = new LimitTracker(file());
        for (int i = 0; i < 3; i++) {
            assertEquals(0, t.tryAcquire("reboot", 100 + i));
        }
        LimitTracker after = new LimitTracker(file());
        assertEquals(3, after.used("reboot", 500));
        assertTrue(after.tryAcquire("reboot", 500) > 0);
    }

    @Test
    public void restartPlayerNeedsTwoMinutesBetweenRuns() throws Exception {
        LimitTracker t = new LimitTracker(file());
        assertEquals(0, t.tryAcquire("restartPlayer", 1000));
        assertEquals(120 - 30, t.tryAcquire("restartPlayer", 1030));
        assertEquals(0, t.tryAcquire("restartPlayer", 1120));
    }

    @Test
    public void refundGivesTheRunBack() throws Exception {
        LimitTracker t = new LimitTracker(file());
        for (int i = 0; i < 3; i++) {
            assertEquals(0, t.tryAcquire("reboot", 100));
        }
        t.refund("reboot", 100);
        assertEquals(2, t.used("reboot", 101));
        assertEquals(0, new LimitTracker(file()).tryAcquire("reboot", 101));
    }

    @Test
    public void aClockThatWentBackDoesNotLockTheCommandForLong() throws Exception {
        LimitTracker t = new LimitTracker(file());
        for (int i = 0; i < 3; i++) {
            assertEquals(0, t.tryAcquire("reboot", 10_000_000));
        }
        // the clock now says an earlier time: the three runs count as "now", they free after one window from now
        long wait = t.tryAcquire("reboot", 5_000_000);
        assertEquals(86400, wait);
    }

    @Test
    public void damagedFileIsIgnoredLineByLine() throws Exception {
        Files.write(file().toPath(), "garbage\nreboot\tnope\nreboot\t100\nnotacommand\t5\n".getBytes("UTF-8"));
        LimitTracker t = new LimitTracker(file());
        assertEquals(1, t.used("reboot", 200));
    }

    @Test
    public void refusesWhenTheCounterCannotBeWritten() throws Exception {
        File blocker = tmp.newFile("blocker");
        LimitTracker t = new LimitTracker(new File(blocker, "limits.txt")); // parent is a file: cannot write
        assertEquals(60, t.tryAcquire("getStatus", 100));
        assertEquals(0, t.used("getStatus", 100));
    }
}
