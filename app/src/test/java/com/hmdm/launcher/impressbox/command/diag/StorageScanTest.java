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

package com.hmdm.launcher.impressbox.command.diag;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class StorageScanTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final StorageScan.Clock ZERO = new StorageScan.Clock() {
        @Override
        public long nowMs() {
            return 0;
        }
    };

    private static void file(File f, int bytes) throws IOException {
        f.getParentFile().mkdirs();
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(new byte[bytes]);
        }
    }

    @Test
    public void sizesEveryChildFolderRecursivelyAndLooseFilesTogether() throws IOException {
        File root = tmp.newFolder();
        file(new File(root, "a/one.bin"), 100);
        file(new File(root, "a/sub/two.bin"), 50);
        file(new File(root, "b/three.bin"), 10);
        file(new File(root, "loose.bin"), 5);
        List<DiagText.FolderSize> l = new StorageScan(ZERO, 1000, 1000).childSizes(root);
        Map<String, Long> byName = new HashMap<>();
        for (DiagText.FolderSize f : l) {
            assertFalse(f.partial);
            byName.put(new File(f.path).getName(), f.bytes);
        }
        assertEquals(3, l.size());
        assertEquals(Long.valueOf(150), byName.get("a"));
        assertEquals(Long.valueOf(10), byName.get("b"));
        assertEquals(Long.valueOf(5), byName.get("(files)"));
    }

    @Test
    public void theFileBudgetMakesFoldersPartial() throws IOException {
        File root = tmp.newFolder();
        file(new File(root, "a/one.bin"), 100);
        file(new File(root, "b/two.bin"), 10);
        List<DiagText.FolderSize> l = new StorageScan(ZERO, 1000, 0).childSizes(root);
        assertEquals(2, l.size());
        for (DiagText.FolderSize f : l) {
            assertTrue(f.partial);
            assertEquals(0, f.bytes);
        }
    }

    @Test
    public void theTimeBudgetMakesFoldersPartial() throws IOException {
        File root = tmp.newFolder();
        file(new File(root, "a/one.bin"), 100);
        final long[] now = {0};
        StorageScan s = new StorageScan(new StorageScan.Clock() {
            @Override
            public long nowMs() {
                return now[0];
            }
        }, 10, 1000);
        now[0] = 11;
        List<DiagText.FolderSize> l = s.childSizes(root);
        assertEquals(1, l.size());
        assertTrue(l.get(0).partial);
    }

    @Test
    public void aMissingFolderGivesNothing() {
        assertTrue(new StorageScan(ZERO, 10, 10).childSizes(new File(tmp.getRoot(), "nope")).isEmpty());
    }
}
