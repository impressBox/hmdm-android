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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class EventQueueTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File dir() throws IOException {
        return tmp.getRoot();
    }

    private File queueFile() throws IOException {
        return new File(dir(), EventQueue.FILE_NAME);
    }

    private static String doc(int i) {
        return "{\"n\":" + i + ",\"text\":\"document " + i + "\"}";
    }

    private static List<String> docs(EventQueue q) {
        return q.peekBatch(Integer.MAX_VALUE, Long.MAX_VALUE).documents;
    }

    private static List<String> expected(int from, int to) {
        List<String> l = new ArrayList<>();
        for (int i = from; i <= to; i++) {
            l.add(doc(i));
        }
        return l;
    }

    private EventQueue fill(EventQueue q, int from, int to) {
        for (int i = from; i <= to; i++) {
            assertTrue(q.append(doc(i), 1000L + i));
        }
        return q;
    }

    // ---- order and batches -------------------------------------------------------------------------------------

    @Test
    public void emptyQueueGivesEmptyBatch() throws IOException {
        EventQueue q = new EventQueue(dir(), 100, 1 << 20);
        assertEquals(0, q.size());
        assertTrue(q.peekBatch(50, 1000).isEmpty());
        assertFalse(q.hasDropped());
        assertTrue(q.takeDropped().isEmpty());
        assertFalse("nothing written for an empty queue", queueFile().exists());
    }

    @Test
    public void batchesComeInOrderAndAreRemovedFromTheFront() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 1000, 1 << 20), 1, 120);
        EventQueue.Batch b1 = q.peekBatch(50, Long.MAX_VALUE);
        assertEquals(expected(1, 50), b1.documents);
        assertEquals("peeking does not remove", 120, q.size());
        q.remove(b1.size());
        EventQueue.Batch b2 = q.peekBatch(50, Long.MAX_VALUE);
        assertEquals(expected(51, 100), b2.documents);
        q.remove(b2.size());
        EventQueue.Batch b3 = q.peekBatch(50, Long.MAX_VALUE);
        assertEquals(expected(101, 120), b3.documents);
        q.remove(b3.size());
        assertEquals(0, q.size());
        assertEquals(0, q.bytes());
    }

    @Test
    public void documentsAppendedWhileABatchIsUploadingStayAfterRemove() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 1000, 1 << 20), 1, 5);
        EventQueue.Batch b = q.peekBatch(3, Long.MAX_VALUE);
        fill(q, 6, 8);
        q.remove(b.size());
        assertEquals(expected(4, 8), docs(q));
    }

    @Test
    public void batchIsClosedByByteLimitButOneDocumentAlwaysFits() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 1000, 1 << 20), 1, 10);
        long one = doc(1).getBytes(StandardCharsets.UTF_8).length + 1;
        EventQueue.Batch b = q.peekBatch(50, one * 3);
        assertTrue(b.size() >= 2 && b.size() <= 3);
        assertTrue(b.bytes <= one * 3 + 4);
        EventQueue.Batch tiny = q.peekBatch(50, 1);
        assertEquals("one document always fits", 1, tiny.size());
        assertEquals(doc(1), tiny.documents.get(0));
    }

    @Test
    public void ndjsonBodyIsOneLinePerDocument() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 1000, 1 << 20), 1, 3);
        String body = new String(q.peekBatch(50, 1 << 20).toNdjson(), StandardCharsets.UTF_8);
        assertEquals(doc(1) + "\n" + doc(2) + "\n" + doc(3) + "\n", body);
        assertEquals(body.length(), q.peekBatch(50, 1 << 20).bytes);
    }

    @Test
    public void documentWithLineEndOrNothingIsRefused() throws IOException {
        EventQueue q = new EventQueue(dir(), 10, 1 << 20);
        assertFalse(q.append("a\nb", 1));
        assertFalse(q.append("a\rb", 1));
        assertFalse(q.append("", 1));
        assertFalse(q.append((String) null, 1));
        assertEquals(0, q.size());
    }

    // ---- overflow ----------------------------------------------------------------------------------------------

    @Test
    public void overflowByRecordsDropsTheOldestAndCountsThem() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 10, 1 << 20), 1, 25);
        assertEquals(10, q.size());
        assertEquals(expected(16, 25), docs(q));
        assertTrue(q.hasDropped());
        List<DropInfo> drops = q.takeDropped();
        assertEquals(1, drops.size());
        assertEquals(DropInfo.QUEUE_FULL, drops.get(0).reason);
        assertEquals(15, drops.get(0).count);
        assertEquals(1001, drops.get(0).fromTs);
        assertEquals(1015, drops.get(0).toTs);
        assertFalse(q.hasDropped());
        assertTrue(q.takeDropped().isEmpty());
    }

    @Test
    public void overflowByBytesDropsTheOldest() throws IOException {
        int one = doc(10).getBytes(StandardCharsets.UTF_8).length;
        EventQueue q = fill(new EventQueue(dir(), 1000, one * 5L + 2), 10, 30);
        assertTrue(q.size() <= 5 && q.size() >= 4);
        assertTrue(q.bytes() <= one * 5L + 2);
        List<String> left = docs(q);
        assertEquals(doc(30), left.get(left.size() - 1));
        assertEquals("what is left is the newest, in order", expected(30 - left.size() + 1, 30), left);
        assertEquals(21 - left.size(), q.takeDropped().get(0).count);
    }

    @Test
    public void oneDocumentBiggerThanTheByteLimitIsStillKept() throws IOException {
        EventQueue q = new EventQueue(dir(), 10, 10);
        assertTrue(q.append(doc(1), 1));
        assertEquals(1, q.size());
        assertTrue(q.append(doc(2), 2));
        assertEquals(expected(2, 2), docs(q));
    }

    @Test
    public void dropReportAndQueueSurviveARestart() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 10, 1 << 20), 1, 25);
        EventQueue again = new EventQueue(dir(), 10, 1 << 20);
        assertEquals(expected(16, 25), docs(again));
        List<DropInfo> drops = again.takeDropped();
        assertEquals(1, drops.size());
        assertEquals(15, drops.get(0).count);
        assertEquals(1001, drops.get(0).fromTs);
        assertEquals(1015, drops.get(0).toTs);
        // handed out, but not acknowledged: a further restart still has them (review N12)
        assertEquals(15, new EventQueue(dir(), 10, 1 << 20).takeDropped().get(0).count);
        again.acknowledgeDropped();
        // reported once: after the acknowledgement a restart has nothing left to report
        assertTrue(new EventQueue(dir(), 10, 1 << 20).takeDropped().isEmpty());
        assertEquals(10, q.size());
    }

    @Test
    public void countsHandedOutSurviveARestartUntilAcknowledged() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 10, 1 << 20), 1, 25);
        assertEquals(15, q.takeDropped().get(0).count);
        EventQueue restarted = new EventQueue(dir(), 10, 1 << 20);
        assertTrue(restarted.hasDropped());
        List<DropInfo> again = restarted.takeDropped();
        assertEquals(15, again.get(0).count);
        assertEquals(1001, again.get(0).fromTs);
        assertEquals(1015, again.get(0).toTs);
        restarted.acknowledgeDropped();
        assertFalse(new EventQueue(dir(), 10, 1 << 20).hasDropped());
    }

    @Test
    public void dropsAddedAfterTheHandOutAreNotAcknowledged() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 10, 1 << 20), 1, 25);
        assertEquals(15, q.takeDropped().get(0).count);
        fill(q, 26, 28); // 3 more are cut while the report is on its way
        q.acknowledgeDropped();
        assertTrue(q.hasDropped());
        EventQueue restarted = new EventQueue(dir(), 10, 1 << 20);
        List<DropInfo> left = restarted.takeDropped();
        assertEquals(1, left.size());
        assertEquals(3, left.get(0).count);
        assertEquals(3, q.takeDropped().get(0).count);
    }

    @Test
    public void handedOutCountsSurviveARewriteOfTheFile() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 10, 1 << 20), 1, 25);
        assertEquals(15, q.takeDropped().get(0).count);
        long rewrites = q.rewriteCount();
        q.remove(q.size()); // an empty queue is rewritten
        assertTrue(q.rewriteCount() > rewrites);
        assertEquals(15, new EventQueue(dir(), 10, 1 << 20).takeDropped().get(0).count);
        q.acknowledgeDropped();
        assertTrue(new EventQueue(dir(), 10, 1 << 20).takeDropped().isEmpty());
    }

    @Test
    public void countsOfDocumentsLostOutsideTheQueueAreKept() throws IOException {
        EventQueue q = new EventQueue(dir(), 10, 1 << 20);
        q.recordDropped(7, 500, 600);
        List<DropInfo> drops = new EventQueue(dir(), 10, 1 << 20).takeDropped();
        assertEquals(1, drops.size());
        assertEquals(7, drops.get(0).count);
        assertEquals(500, drops.get(0).fromTs);
        assertEquals(600, drops.get(0).toTs);
    }

    @Test
    public void zLineWithoutCountClearsTheReason() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 10, 1 << 20), 1, 25);
        assertTrue(q.hasDropped());
        // the form older builds wrote
        byte[] body = DropInfo.QUEUE_FULL.getBytes(StandardCharsets.UTF_8);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(body, 0, body.length);
        String line = "Z " + String.format("%08x", crc.getValue()) + " " + DropInfo.QUEUE_FULL + "\n";
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(queueFile(), true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
        }
        assertFalse(new EventQueue(dir(), 10, 1 << 20).hasDropped());
    }

    @Test
    public void lowerLimitAfterRestartTrimsTheOldest() throws IOException {
        fill(new EventQueue(dir(), 100, 1 << 20), 1, 20);
        EventQueue q = new EventQueue(dir(), 5, 1 << 20);
        assertEquals(expected(16, 20), docs(q));
        assertEquals(15, q.takeDropped().get(0).count);
        assertEquals(expected(16, 20), docs(new EventQueue(dir(), 5, 1 << 20)));
    }

    @Test
    public void fileStaysBoundedWhileTheQueueRunsFullForALongTime() throws IOException {
        int one = doc(1000).getBytes(StandardCharsets.UTF_8).length;
        long maxBytes = one * 50L;
        EventQueue q = new EventQueue(dir(), 40, maxBytes);
        for (int i = 0; i < 5000; i++) {
            q.append(doc(i), i);
            if (i % 7 == 0) {
                q.remove(1);
            }
        }
        assertTrue("file " + queueFile().length(), queueFile().length() < 4 * maxBytes);
        List<String> before = docs(q);
        assertEquals(before, docs(new EventQueue(dir(), 40, maxBytes)));
        assertEquals(doc(4999), before.get(before.size() - 1));
    }

    // ---- flash writes -------------------------------------------------------------------------------------------

    private static final class TestClock implements EventDocuments.Clock {
        long now = 1_797_235_200_000L;

        @Override
        public long nowMs() {
            return now;
        }
    }

    /**
     * A 24 h outage with steady logging on a full queue: one document every 5 s (17 280) with an upload attempt every
     * 30 s that finds drops to report. The file is rewritten only when it has grown to twice the byte limit, so the
     * number of full rewrites stays small (see below), whatever the number of attempts.
     */
    @Test
    public void dayOfOutageCausesAtMostFortyFullRewrites() throws IOException {
        TestClock clock = new TestClock();
        long maxBytes = 200_000;
        EventQueue q = new EventQueue(dir(), 100_000, maxBytes, clock);
        long reports = 0;
        for (int i = 0; i < 17_280; i++) {
            String d = doc(i) + "                                                  ";
            q.append(d, clock.now);
            clock.now += 5_000;
            if (i % 6 == 0 && q.hasDropped()) {
                reports += q.takeDropped().size();
            }
        }
        assertTrue(reports > 100);
        // 17 280 documents of about 95 bytes, each with a record, a trim and a drop line (about 220 bytes of file),
        // is about 3.5 MB of appends; a rewrite leaves about 245 KB and the next comes at 400 KB: about 25 rewrites. Bound: 40
        // per day (the old code rewrote at every upload attempt that found drops: more than 100 here).
        assertTrue("rewrites " + q.rewriteCount(), q.rewriteCount() <= 40);
        assertTrue(q.bytes() <= maxBytes);
        assertTrue("file " + queueFile().length(), queueFile().length() < 3 * maxBytes);
        List<String> before = docs(q);
        assertEquals(before, docs(new EventQueue(dir(), 100_000, maxBytes, clock)));
    }

    @Test
    public void takeDroppedDoesNotRewriteTheFile() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 5, 1 << 20), 1, 40);
        long rewrites = q.rewriteCount();
        long length = queueFile().length();
        assertEquals(1, q.takeDropped().size());
        assertEquals(length, queueFile().length()); // the hand-out writes nothing
        q.acknowledgeDropped();
        assertEquals(rewrites, q.rewriteCount());
        assertTrue(queueFile().length() - length < 100); // the acknowledgement is one short line
        assertTrue(q.takeDropped().isEmpty());
    }

    // ---- disk trouble -------------------------------------------------------------------------------------------

    private File blockQueueFile() throws IOException {
        File block = queueFile();
        assertTrue(block.mkdir());
        assertTrue(new File(block, "x").createNewFile()); // not empty: it cannot be replaced or deleted
        return block;
    }

    private void unblock(File block) {
        new File(block, "x").delete();
        block.delete();
    }

    @Test
    public void failedWritesKeepTheQueueInMemoryAndWaitBeforeTryingAgain() throws IOException {
        TestClock clock = new TestClock();
        File block = blockQueueFile();
        EventQueue q = new EventQueue(dir(), 1000, 1 << 20, clock);
        fill(q, 1, 3);
        assertTrue(q.isFileDirty());
        assertEquals(expected(1, 3), docs(q));
        unblock(block); // the disk is fine again, but the waiting time has not passed
        clock.now += 30_000;
        fill(q, 4, 6);
        assertTrue(q.isFileDirty());
        assertFalse(queueFile().exists());
        assertEquals(0, q.rewriteCount());
        clock.now += 31_000;
        fill(q, 7, 8);
        assertFalse(q.isFileDirty());
        assertEquals(1, q.rewriteCount());
        assertEquals(expected(1, 8), docs(new EventQueue(dir(), 1000, 1 << 20, clock)));
    }

    @Test
    public void failedRewriteDeletesItsTemporaryFileAndBacksOff() throws IOException {
        TestClock clock = new TestClock();
        File block = blockQueueFile();
        EventQueue q = new EventQueue(dir(), 1000, 1 << 20, clock);
        fill(q, 1, 2);
        clock.now += 61_000;
        // the rewrite writes the temporary file, then cannot rename it over the blocked name
        fill(q, 3, 3);
        File tmpFile = new File(queueFile().getPath() + ".tmp");
        assertFalse("tmp file left behind", tmpFile.exists());
        assertTrue(q.isFileDirty());
        assertEquals(0, q.rewriteCount());
        assertEquals(expected(1, 3), docs(q));
        // within the waiting time no new attempt is made (nothing is written even though the name is free now)
        unblock(block);
        fill(q, 4, 4);
        assertFalse(queueFile().exists());
        clock.now += 61_000;
        fill(q, 5, 5);
        assertFalse(q.isFileDirty());
        assertFalse(tmpFile.exists());
        assertEquals(expected(1, 5), docs(new EventQueue(dir(), 1000, 1 << 20, clock)));
    }

    @Test
    public void memoryStaysBoundedWhileTheDiskIsFull() throws IOException {
        TestClock clock = new TestClock();
        blockQueueFile();
        EventQueue q = new EventQueue(dir(), 50, 1 << 20, clock);
        for (int i = 0; i < 5000; i++) {
            q.append(doc(i), i);
            clock.now += 1000;
        }
        assertEquals(50, q.size());
        assertEquals(doc(4999), docs(q).get(49));
        assertEquals(4950, q.takeDropped().get(0).count);
        assertFalse(new File(queueFile().getPath() + ".tmp").exists());
    }

    // ---- restart -----------------------------------------------------------------------------------------------

    @Test
    public void queueSurvivesARestartInOrder() throws IOException {
        fill(new EventQueue(dir(), 1000, 1 << 20), 1, 30);
        EventQueue again = new EventQueue(dir(), 1000, 1 << 20);
        assertEquals(expected(1, 30), docs(again));
        assertTrue(again.takeDropped().isEmpty());
        again.append(doc(31), 31);
        assertEquals(expected(1, 31), docs(new EventQueue(dir(), 1000, 1 << 20)));
    }

    @Test
    public void removedDocumentsStayRemovedAfterARestart() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 1000, 1 << 20), 1, 10);
        q.remove(4);
        q.append(doc(11), 11);
        q.remove(2);
        assertEquals(expected(7, 11), docs(new EventQueue(dir(), 1000, 1 << 20)));
        q.remove(100);
        assertEquals(0, new EventQueue(dir(), 1000, 1 << 20).size());
    }

    @Test
    public void directoryIsCreatedWhenMissing() throws IOException {
        File sub = new File(dir(), "a/b");
        EventQueue q = new EventQueue(sub, 10, 1 << 20);
        assertTrue(q.append(doc(1), 1));
        q.remove(1);
        q.append(doc(2), 2); // rewrite path creates the folder
        assertEquals(expected(2, 2), docs(new EventQueue(sub, 10, 1 << 20)));
    }

    // ---- damaged file ------------------------------------------------------------------------------------------

    @Test
    public void truncatedLastLineIsDroppedAndTheGoodRecordsKept() throws IOException {
        fill(new EventQueue(dir(), 1000, 1 << 20), 1, 10);
        long len = queueFile().length();
        try (RandomAccessFile f = new RandomAccessFile(queueFile(), "rw")) {
            f.setLength(len - 7); // power cut in the middle of the last line
        }
        EventQueue q = new EventQueue(dir(), 1000, 1 << 20);
        assertEquals(expected(1, 9), docs(q));
        List<DropInfo> drops = q.takeDropped();
        assertEquals(1, drops.size());
        assertEquals(DropInfo.CORRUPT_FILE, drops.get(0).reason);
        assertEquals(1, drops.get(0).count);
        // the file is whole again: new documents do not stick to the cut line
        q.append(doc(11), 11);
        assertEquals(expected(1, 9).size() + 1, new EventQueue(dir(), 1000, 1 << 20).size());
        assertEquals(doc(11), docs(new EventQueue(dir(), 1000, 1 << 20)).get(9));
    }

    @Test
    public void damagedLineInTheMiddleLosesOnlyThatRecord() throws IOException {
        fill(new EventQueue(dir(), 1000, 1 << 20), 1, 10);
        byte[] data = Files.readAllBytes(queueFile().toPath());
        String text = new String(data, StandardCharsets.UTF_8);
        int at = text.indexOf("document 5");
        data[at + 3] = 'X'; // flips a byte inside record 5: its CRC no longer fits
        Files.write(queueFile().toPath(), data);
        EventQueue q = new EventQueue(dir(), 1000, 1 << 20);
        List<String> expected = expected(1, 10);
        expected.remove(4);
        assertEquals(expected, docs(q));
        assertEquals(1, q.takeDropped().get(0).count);
    }

    @Test
    public void garbageLinesAreSkippedAndGoodOnesAroundThemKept() throws IOException {
        fill(new EventQueue(dir(), 1000, 1 << 20), 1, 3);
        byte[] good = Files.readAllBytes(queueFile().toPath());
        try (FileOutputStream out = new FileOutputStream(queueFile())) {
            out.write(new byte[]{0, 1, 2, (byte) 0xff, (byte) 0xfe, '\n'});
            out.write("not a record at all\n".getBytes(StandardCharsets.UTF_8));
            out.write(good);
            out.write("R 00000000 123 {\"x\":1}\n".getBytes(StandardCharsets.UTF_8));
            out.write("\n\n".getBytes(StandardCharsets.UTF_8));
        }
        EventQueue q = new EventQueue(dir(), 1000, 1 << 20);
        assertEquals(expected(1, 3), docs(q));
        assertTrue(q.takeDropped().get(0).count >= 3);
    }

    @Test
    public void completelyRandomFileDoesNotCrashAndTheQueueWorksAfterwards() throws IOException {
        byte[] noise = new byte[50000];
        new Random(42).nextBytes(noise);
        Files.write(queueFile().toPath(), noise);
        EventQueue q = new EventQueue(dir(), 100, 1 << 20);
        assertEquals(0, q.size());
        assertTrue(q.append(doc(1), 1));
        assertEquals(expected(1, 1), docs(new EventQueue(dir(), 100, 1 << 20)));
    }

    @Test
    public void emptyFileAndFileWithOnlyNewlinesAreFine() throws IOException {
        assertTrue(queueFile().createNewFile());
        assertEquals(0, new EventQueue(dir(), 10, 100).size());
        Files.write(queueFile().toPath(), "\n\n\n".getBytes(StandardCharsets.UTF_8));
        EventQueue q = new EventQueue(dir(), 10, 100);
        assertEquals(0, q.size());
        assertTrue(q.append(doc(1), 1));
    }

    @Test
    public void hugeFileIsReadFromItsEndOnly() throws IOException {
        EventQueue q = fill(new EventQueue(dir(), 100000, 1 << 20), 1, 3);
        // a crashed predecessor left a file far bigger than the limits allow
        long limit = 2000;
        try (FileOutputStream out = new FileOutputStream(queueFile())) {
            byte[] filler = ("R 00000000 1 {\"junk\":\"" + "j".repeat(200) + "\"}\n").getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 400; i++) {
                out.write(filler);
            }
            for (int i = 4; i <= 6; i++) {
                String body = i + " " + doc(i);
                java.util.zip.CRC32 c = new java.util.zip.CRC32();
                c.update(body.getBytes(StandardCharsets.UTF_8));
                out.write(("R " + String.format("%08x", c.getValue()) + " " + body + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
        }
        EventQueue r = new EventQueue(dir(), 100, limit);
        assertEquals(expected(4, 6), docs(r));
        assertNotEquals(0, q.size());
    }
}
