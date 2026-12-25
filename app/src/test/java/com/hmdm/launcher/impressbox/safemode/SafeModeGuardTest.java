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
package com.hmdm.launcher.impressbox.safemode;

import static com.hmdm.launcher.impressbox.safemode.SafeModeGuard.Mode.BARE;
import static com.hmdm.launcher.impressbox.safemode.SafeModeGuard.Mode.NORMAL;
import static com.hmdm.launcher.impressbox.safemode.SafeModeGuard.Mode.SAFE;
import static com.hmdm.launcher.impressbox.safemode.SafeModeGuard.STABLE_MS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class SafeModeGuardTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private File file;

    @Before
    public void setUp() throws IOException {
        file = new File(folder.getRoot(), "safemode/state.txt");
    }

    private SafeModeGuard start() {
        return new SafeModeGuard(file, 100, 1000);
    }

    private void crashingStarts(int n) {
        for (int i = 0; i < n; i++) {
            start().crash(2000);
        }
    }

    @Test
    public void threeEarlyCrashesInARowEnterSafeMode() {
        crashingStarts(2);
        assertEquals(NORMAL, start().mode());
        assertEquals(-1, start().retryDelayMs());
        crashingStarts(1);
        assertEquals(SAFE, start().mode());
        assertEquals(30 * 60_000L, start().retryDelayMs());
    }

    @Test
    public void startsThatEndWithoutAnExceptionDoNotCount() {
        for (int i = 0; i < 10; i++) {
            start();
        }
        assertEquals(NORMAL, start().mode());
        assertFalse(file.exists());
        // nor do they break a row of crashes
        crashingStarts(2);
        start();
        crashingStarts(1);
        assertEquals(SAFE, start().mode());
    }

    @Test
    public void lateCrashAndSecondReportOfOneCrashDoNotCount() {
        for (int i = 0; i < 5; i++) {
            start().crash(1000 + STABLE_MS);
        }
        assertEquals(0, start().crashes());
        SafeModeGuard g = start();
        g.crash(2000);
        g.crash(2001);
        assertEquals(1, start().crashes());
    }

    @Test
    public void aStableRunStartsTheCountAgain() {
        crashingStarts(2);
        assertFalse(start().stable());
        crashingStarts(2);
        assertEquals(NORMAL, start().mode());
    }

    @Test
    public void crashesInSafeModeLeadToBareMode() {
        crashingStarts(3 + 2);
        assertEquals(SAFE, start().mode());
        crashingStarts(1);
        assertEquals(BARE, start().mode());
    }

    @Test
    public void aStableSafeRunForgetsSafeModeCrashes() {
        crashingStarts(3 + 2);
        start().stable();
        crashingStarts(2);
        assertEquals(SAFE, start().mode());
    }

    @Test
    public void launchFaultsAreClearedOnceOnEnteringSafeAndBare() {
        assertFalse(start().clearLaunchFaults());
        crashingStarts(3);
        assertTrue(start().clearLaunchFaults());
        crashingStarts(1);
        assertFalse(start().clearLaunchFaults());
        crashingStarts(2);
        assertTrue(start().clearLaunchFaults());
        crashingStarts(1);
        assertFalse(start().clearLaunchFaults());
    }

    @Test
    public void aFailedRetryBacksOffAndReturnsToSafeMode() {
        crashingStarts(3);
        long[] next = {2 * 3_600_000L, 6 * 3_600_000L, 6 * 3_600_000L};
        for (long delay : next) {
            SafeModeGuard g = start();
            g.retry(5_000_000);
            assertEquals(NORMAL, g.mode());
            g.crash(5_000_001);
            assertEquals(SAFE, start().mode());
            assertEquals(delay, start().retryDelayMs());
        }
    }

    @Test
    public void aRetryThatSurvivesEndsSafeMode() {
        crashingStarts(3);
        SafeModeGuard g = start();
        g.retry(5_000_000);
        assertTrue(g.stable());
        assertEquals(NORMAL, start().mode());
        assertEquals(0, start().failedRetries());
    }

    @Test
    public void aRetryCutOffWithoutAnExceptionChangesNothing() {
        crashingStarts(3);
        start().retry(5_000_000);
        assertEquals(SAFE, start().mode());
        assertEquals(30 * 60_000L, start().retryDelayMs());
    }

    @Test
    public void theWaitForARetryAddsUpAcrossRestarts() {
        crashingStarts(3);
        start().waited(1000 + 10 * 60_000L);
        assertEquals(20 * 60_000L, start().retryDelayMs());
        SafeModeGuard g = start();
        g.waited(1000 + 5 * 60_000L);
        g.waited(1000 + 12 * 60_000L);
        assertEquals(8 * 60_000L, start().retryDelayMs());
    }

    @Test
    public void aWaitedOutRetryStillGivesTheProcessTimeToBeStable() {
        crashingStarts(3);
        start().waited(1000 + 24 * 3_600_000L);
        assertEquals(STABLE_MS, start().retryDelayMs());
    }

    @Test
    public void aRetryStartsTheWaitAgain() {
        crashingStarts(3);
        start().waited(1000 + 29 * 60_000L);
        start().retry(5_000_000);
        assertEquals(30 * 60_000L, start().retryDelayMs());
    }

    @Test
    public void nothingIsWaitedOrWrittenInNormalMode() {
        start().waited(1000 + 3_600_000L);
        assertFalse(file.exists());
    }

    @Test
    public void aNewVersionStartsFromZero() {
        crashingStarts(6);
        assertEquals(NORMAL, new SafeModeGuard(file, 101, 0).mode());
        assertEquals(0, new SafeModeGuard(file, 101, 0).crashes());
    }

    @Test
    public void damagedOrUnusableStateMeansNormalStart() throws IOException {
        file.getParentFile().mkdirs();
        for (String text : new String[]{"", "junk", "100 9", "100 x 0 0"}) {
            Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
            assertEquals(text, NORMAL, start().mode());
        }
        // the state cannot be written: its directory is a file. Nothing is thrown.
        File blocked = folder.newFile("blocked");
        SafeModeGuard g = new SafeModeGuard(new File(blocked, "state.txt"), 100, 0);
        g.crash(1);
        g.stable();
        assertEquals(NORMAL, new SafeModeGuard(new File(blocked, "state.txt"), 100, 0).mode());
    }
}
