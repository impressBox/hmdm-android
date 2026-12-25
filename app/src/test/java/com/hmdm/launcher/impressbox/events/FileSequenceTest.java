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
package com.hmdm.launcher.impressbox.events;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.TimeZone;

public class FileSequenceTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void countsFromOneAndContinuesAfterARestart() throws IOException {
        File f = new File(tmp.getRoot(), "seq");
        FileSequence s = new FileSequence(f);
        assertEquals(1, s.next());
        assertEquals(2, s.next());
        assertEquals(3, new FileSequence(f).next());
    }

    @Test
    public void damagedFileStartsOverInsteadOfCrashing() throws IOException {
        File f = new File(tmp.getRoot(), "seq");
        Files.write(f.toPath(), new byte[]{(byte) 0xff, 'x'});
        assertEquals(1, new FileSequence(f).next());
    }

    @Test
    public void queueAndBuilderWorkTogetherAndReportDrops() throws IOException {
        File dir = tmp.newFolder("q");
        EventDocuments b = new EventDocuments("LAB_X", "S", "6.39.2", new FileSequence(new File(dir, "seq")),
                new EventDocuments.Clock() {
                    long t = 1797235211050L;

                    @Override
                    public long nowMs() {
                        return t++;
                    }
                }, TimeZone.getTimeZone("UTC"));
        EventQueue q = new EventQueue(dir, 5, 1 << 20);
        for (int i = 0; i < 8; i++) {
            q.append(b.plain("info", "line " + i));
        }
        List<DropInfo> drops = q.takeDropped();
        assertEquals(1, drops.size());
        q.append(b.eventsDropped(drops.get(0).count, drops.get(0).fromTs, drops.get(0).toTs, drops.get(0).reason));
        EventQueue after = new EventQueue(dir, 5, 1 << 20);
        List<String> docs = after.peekBatch(50, 1 << 20).documents;
        assertEquals(5, docs.size());
        assertTrue(docs.get(4), docs.get(4).contains("\"dropped\\\":3"));
        assertTrue(docs.get(0), docs.get(0).contains("\"seq\":5,"));
    }
}
