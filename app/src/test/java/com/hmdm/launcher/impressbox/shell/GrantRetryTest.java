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
package com.hmdm.launcher.impressbox.shell;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class GrantRetryTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final long T = 1_700_000_000_000L;

    private GrantRetry retry(File f) {
        return new GrantRetry(new GrantRetry.FileStore(f), GrantRetry.RETRY_MS);
    }

    @Test
    public void firstAttemptPassesThenWaits() {
        File f = new File(tmp.getRoot(), "adb/grant-attempt");
        GrantRetry r = retry(f);
        assertTrue(r.begin(T));
        assertFalse(r.begin(T + 1000));
        assertFalse(r.begin(T + GrantRetry.RETRY_MS - 1));
        assertTrue(r.begin(T + GrantRetry.RETRY_MS));
    }

    @Test
    public void aRestartDoesNotAttemptAgainAtOnce() {
        File f = new File(tmp.getRoot(), "grant-attempt");
        assertTrue(retry(f).begin(T));
        // the process was killed by the grant; the next process starts a minute later
        assertFalse(retry(f).begin(T + 60_000));
        assertEquals(Long.toString(T), new String(read(f), StandardCharsets.UTF_8).trim());
    }

    @Test
    public void theTimeIsStoredBeforeTheCallerRunsTheGrant() {
        File f = new File(tmp.getRoot(), "grant-attempt");
        assertTrue(retry(f).begin(T));
        assertTrue(f.isFile());
    }

    @Test
    public void noAttemptWhenTheGuardCannotBeStored() {
        GrantRetry r = new GrantRetry(new GrantRetry.Store() {
            @Override
            public long read() {
                return 0;
            }

            @Override
            public void write(long ms) throws IOException {
                throw new IOException("read-only");
            }
        }, GrantRetry.RETRY_MS);
        assertFalse(r.begin(T));
    }

    @Test
    public void aClockThatWentBackDoesNotBlockForGood() {
        File f = new File(tmp.getRoot(), "grant-attempt");
        assertTrue(retry(f).begin(T + 10 * 86_400_000L));
        assertTrue(retry(f).begin(T));
        assertFalse(retry(f).begin(T + 1000));
    }

    @Test
    public void aDamagedFileCountsAsItsModificationTime() throws Exception {
        File f = new File(tmp.getRoot(), "grant-attempt");
        Files.write(f.toPath(), "garbage".getBytes(StandardCharsets.UTF_8));
        assertTrue(f.setLastModified(T));
        assertFalse(retry(f).begin(T + 1000));
        assertTrue(retry(f).begin(T + GrantRetry.RETRY_MS));
    }

    private static byte[] read(File f) {
        try {
            return Files.readAllBytes(f.toPath());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
