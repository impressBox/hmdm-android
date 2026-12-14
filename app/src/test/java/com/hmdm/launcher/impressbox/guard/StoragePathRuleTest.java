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
package com.hmdm.launcher.impressbox.guard;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class StoragePathRuleTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File root() throws IOException {
        File root = tmp.newFolder("storage");
        new File(root, "media").mkdirs();
        return root;
    }

    @Test
    public void aPathUnderTheRootIsAccepted() throws IOException {
        File root = root();
        assertNotNull(StoragePathRule.resolveUnder(root, "media/a.txt"));
        assertNotNull(StoragePathRule.resolveUnder(root, "media/../media/b"));
    }

    @Test
    public void parentPartsLeavingTheRootAreRefused() throws IOException {
        File root = root();
        assertNull(StoragePathRule.resolveUnder(root, "../outside"));
        assertNull(StoragePathRule.resolveUnder(root, "media/../../outside"));
        assertNull(StoragePathRule.resolveUnder(root, "../storage2/x"));
    }

    @Test
    public void theRootItselfIsRefused() throws IOException {
        File root = root();
        assertNull(StoragePathRule.resolveUnder(root, ""));
        assertNull(StoragePathRule.resolveUnder(root, "."));
        assertNull(StoragePathRule.resolveUnder(root, "media/.."));
    }

    @Test
    public void aSiblingWithTheSamePrefixIsOutside() throws IOException {
        File root = root();
        File sibling = tmp.newFolder("storage-evil");
        assertFalse(StoragePathRule.isStrictlyInside(root, sibling));
    }

    @Test
    public void aLinkLeadingOutIsRefused() throws IOException {
        File root = root();
        File outside = tmp.newFolder("outside");
        Path link = new File(root, "link").toPath();
        try {
            Files.createSymbolicLink(link, outside.toPath());
        } catch (UnsupportedOperationException | IOException e) {
            return; // no symbolic links on this file system
        }
        assertNull(StoragePathRule.resolveUnder(root, "link/file"));
        assertTrue(StoragePathRule.isStrictlyInside(root, new File(root, "media")));
    }

    @Test
    public void nulAndNullInputsAreRefused() throws IOException {
        File root = root();
        assertNull(StoragePathRule.resolveUnder(root, null));
        assertNull(StoragePathRule.resolveUnder(null, "a"));
        assertNull(StoragePathRule.resolveUnder(root, "a\0b"));
    }
}
