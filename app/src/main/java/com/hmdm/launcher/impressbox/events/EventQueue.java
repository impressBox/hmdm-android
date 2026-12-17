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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Bounded queue of log documents in a file (docs/launcher-events.json, "Size limits"). Pure Java: java.io only, the
 * directory is injected, so JVM tests use a temporary folder.
 *
 * - When it holds more than maxRecords documents or maxBytes (UTF-8 bytes of the documents), the oldest are deleted
 *   and counted; takeDropped() hands the counts out so the caller can write one launcher.events.dropped.
 * - peekBatch() returns the oldest documents in order, closed by a document and a byte limit; remove(n) deletes the
 *   first n after a successful upload. Documents appended meanwhile stay.
 * - The file is a log of lines, each with its own CRC32: "R crc ts json" (a document), "T crc n" (the first n
 *   documents are gone), "M crc reason count from to" (a drop report). It is only appended to; it is rewritten
 *   (temporary file, then rename) when it has grown to twice the byte limit and at start when anything in it was
 *   not valid. A truncated last line or a damaged line is skipped, every other line is kept, and the loss is
 *   reported as a corruptFile drop.
 * - "Z crc reason count" says that count drops of that reason were acknowledged (acknowledgeDropped, after the log
 *   server answered 2xx for the report): they are not counted again after a restart. Counts handed out by
 *   takeDropped stay in the file (and in a rewrite) until then, so a restart between the hand-out and the answer
 *   brings them back. A "Z crc reason" line without a count (older files) clears the whole reason.
 * - Nothing here throws on I/O trouble: the queue keeps working in memory. After a failed write the file is not
 *   touched again for {@link #WRITE_RETRY_MS}; then it is rewritten in one go from memory (the failed temporary
 *   file is deleted at once, so a full disk does not keep a partial copy). Memory stays bounded by the limits.
 * - Flash writes: a document costs one appended line; the file is rewritten only when it has grown to twice the
 *   byte limit, so at most one full rewrite per maxBytes of appended data (see {@link #rewriteCount()}).
 */
public final class EventQueue {

    public static final String FILE_NAME = "events.queue";

    /** Limits of docs/launcher-events.json. */
    public static final int DEFAULT_MAX_RECORDS = 2000;
    public static final long DEFAULT_MAX_BYTES = 4L * 1024 * 1024;
    public static final int MAX_BATCH_DOCUMENTS = 50;
    public static final long MAX_BATCH_BYTES = 524288;
    /** After a failed file write, memory only for this long. */
    public static final long WRITE_RETRY_MS = 60_000;

    private static final class Record {
        final String json;
        final long ts;
        final int bytes;

        Record(String json, long ts) {
            this.json = json;
            this.ts = ts;
            this.bytes = json.getBytes(StandardCharsets.UTF_8).length;
        }
    }

    /** The oldest documents, in order. */
    public static final class Batch {
        public final List<String> documents;
        public final long bytes;

        Batch(List<String> documents, long bytes) {
            this.documents = documents;
            this.bytes = bytes;
        }

        public int size() {
            return documents.size();
        }

        public boolean isEmpty() {
            return documents.isEmpty();
        }

        /** The NDJSON body before gzip: every document followed by a line end. */
        public byte[] toNdjson() {
            StringBuilder sb = new StringBuilder();
            for (String d : documents) {
                sb.append(d).append('\n');
            }
            return sb.toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    private final File file;
    private final int maxRecords;
    private final long maxBytes;
    private final ArrayDeque<Record> records = new ArrayDeque<>();
    private long liveBytes;
    private long fileBytes;
    private boolean fileDirty;      // the file does not match memory: rewrite before the next append
    private long writeRetryAt;      // no file work before this time after a failure
    private long rewrites;
    private final EventDocuments.Clock clock;
    private final long[] dropCount = new long[2];
    private final long[] dropFrom = new long[2];
    private final long[] dropTo = new long[2];
    // handed out by takeDropped, not yet acknowledged: still part of the file
    private final long[] flightCount = new long[2];
    private final long[] flightFrom = new long[2];
    private final long[] flightTo = new long[2];
    private static final String[] REASONS = {DropInfo.QUEUE_FULL, DropInfo.CORRUPT_FILE};

    public EventQueue(File directory, int maxRecords, long maxBytes) {
        this(directory, maxRecords, maxBytes, new EventDocuments.Clock() {
            @Override
            public long nowMs() {
                return System.currentTimeMillis();
            }
        });
    }

    public EventQueue(File directory, int maxRecords, long maxBytes, EventDocuments.Clock clock) {
        this.clock = clock;
        this.file = new File(directory, FILE_NAME);
        this.maxRecords = Math.max(1, maxRecords);
        this.maxBytes = Math.max(1, maxBytes);
        load();
    }

    // ---- public API --------------------------------------------------------------------------------------------

    /** Adds a document at the end. Returns false when it was refused (it has a line end or is empty). */
    public synchronized boolean append(String json, long ts) {
        if (json == null || json.isEmpty() || json.indexOf('\n') >= 0 || json.indexOf('\r') >= 0) {
            return false;
        }
        Record r = new Record(json, ts);
        records.addLast(r);
        liveBytes += r.bytes;
        long[] dropped = trimToLimits();
        if (fileDirty || fileBytes > 2 * maxBytes) {
            rewriteIfAllowed();
            return true;
        }
        StringBuilder sb = new StringBuilder(recordLine(r));
        if (dropped[0] > 0) {
            // replayed in this order: the new document is added, then the oldest ones are cut, as in memory
            sb.append(line('T', Long.toString(dropped[0])));
            sb.append(line('M', DropInfo.QUEUE_FULL + " " + dropped[0] + " " + dropped[1] + " " + dropped[2]));
        }
        appendToFile(sb.toString());
        return true;
    }

    public synchronized boolean append(BuiltDocument d) {
        return append(d.json, d.ts);
    }

    /** Full rewrites of the file so far (flash wear), for tests and the heartbeat. */
    public synchronized long rewriteCount() {
        return rewrites;
    }

    /** True while the file does not match memory (a write failed and is waiting for its retry). */
    public synchronized boolean isFileDirty() {
        return fileDirty;
    }

    public synchronized int size() {
        return records.size();
    }

    public synchronized long bytes() {
        return liveBytes;
    }

    /** The oldest documents, at most maxDocuments and maxBatchBytes; at least one when the queue is not empty. */
    public synchronized Batch peekBatch(int maxDocuments, long maxBatchBytes) {
        List<String> docs = new ArrayList<>();
        long total = 0;
        for (Record r : records) {
            long add = r.bytes + 1L; // the line end
            if (docs.size() >= maxDocuments || (!docs.isEmpty() && total + add > maxBatchBytes)) {
                break;
            }
            docs.add(r.json);
            total += add;
        }
        return new Batch(docs, total);
    }

    /** Deletes the first n documents (they were delivered). */
    public synchronized void remove(int n) {
        int removed = 0;
        while (removed < n && !records.isEmpty()) {
            liveBytes -= records.pollFirst().bytes;
            removed++;
        }
        if (removed == 0) {
            return;
        }
        if (fileDirty || records.isEmpty()) {
            rewriteIfAllowed();
        } else {
            appendToFile(line('T', Integer.toString(removed)));
        }
    }

    /** True when documents were deleted and not reported yet. */
    public synchronized boolean hasDropped() {
        return dropCount[0] > 0 || dropCount[1] > 0;
    }

    /**
     * Hands out the drop counts (queueFull, corruptFile) and clears them from the live counts. Empty when nothing
     * was dropped. The counts stay in the file until {@link #acknowledgeDropped()}: a restart before that brings them
     * back. No file work here.
     */
    public synchronized List<DropInfo> takeDropped() {
        List<DropInfo> out = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            if (dropCount[i] > 0) {
                out.add(new DropInfo(REASONS[i], dropCount[i], dropFrom[i], dropTo[i]));
                if (flightCount[i] == 0) {
                    flightFrom[i] = dropFrom[i];
                    flightTo[i] = dropTo[i];
                } else {
                    if (dropFrom[i] > 0 && (flightFrom[i] == 0 || dropFrom[i] < flightFrom[i])) {
                        flightFrom[i] = dropFrom[i];
                    }
                    flightTo[i] = Math.max(flightTo[i], dropTo[i]);
                }
                flightCount[i] += dropCount[i];
                dropCount[i] = 0;
                dropFrom[i] = 0;
                dropTo[i] = 0;
            }
        }
        return out;
    }

    /**
     * The log server took the report (2xx) or refused it for good: everything handed out so far is done. Appends one
     * short "Z" line per reason with the acknowledged count (a full rewrite here cost 4 MB per call).
     */
    public synchronized void acknowledgeDropped() {
        StringBuilder cleared = new StringBuilder();
        for (int i = 0; i < 2; i++) {
            if (flightCount[i] > 0) {
                cleared.append(line('Z', REASONS[i] + " " + flightCount[i]));
                flightCount[i] = 0;
                flightFrom[i] = 0;
                flightTo[i] = 0;
            }
        }
        if (cleared.length() > 0 && !fileDirty) {
            appendToFile(cleared.toString());
        }
    }

    /** Counts documents lost outside the queue (the uploader's hand-off) so they are kept in the file like the rest. */
    public synchronized void recordDropped(long count, long from, long to) {
        if (count <= 0) {
            return;
        }
        addDrop(0, count, from, to);
        appendToFile(line('M', DropInfo.QUEUE_FULL + " " + count + " " + from + " " + to));
    }

    // ---- limits ------------------------------------------------------------------------------------------------

    /** Deletes the oldest documents until the limits hold. Returns {count, fromTs, toTs} of what was deleted. */
    private long[] trimToLimits() {
        long count = 0;
        long from = 0;
        long to = 0;
        while (records.size() > maxRecords || (liveBytes > maxBytes && records.size() > 1)) {
            Record r = records.pollFirst();
            liveBytes -= r.bytes;
            if (count == 0) {
                from = r.ts;
            } else if (r.ts > 0 && (from == 0 || r.ts < from)) {
                from = r.ts;
            }
            to = Math.max(to, r.ts);
            count++;
        }
        if (count > 0) {
            addDrop(0, count, from, to);
        }
        return new long[]{count, from, to};
    }

    private void addDrop(int i, long count, long from, long to) {
        if (dropCount[i] == 0) {
            dropFrom[i] = from;
            dropTo[i] = to;
        } else {
            if (from > 0 && (dropFrom[i] == 0 || from < dropFrom[i])) {
                dropFrom[i] = from;
            }
            dropTo[i] = Math.max(dropTo[i], to);
        }
        dropCount[i] += count;
    }

    // ---- file --------------------------------------------------------------------------------------------------

    private static String line(char kind, String body) {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        CRC32 crc = new CRC32();
        crc.update(b, 0, b.length);
        return kind + " " + String.format("%08x", crc.getValue()) + " " + body + "\n";
    }

    private static String recordLine(Record r) {
        return line('R', r.ts + " " + r.json);
    }

    private void appendToFile(String text) {
        if (fileDirty) {
            return; // memory is ahead of the file; the next rewrite brings it back
        }
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory()) {
            dir.mkdirs();
        }
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(b);
            fileBytes += b.length;
        } catch (IOException e) {
            failedWrite();
        }
    }

    private void failedWrite() {
        fileDirty = true;
        writeRetryAt = clock.nowMs() + WRITE_RETRY_MS;
    }

    /** A rewrite, but not while the last failed one is still in its waiting time. */
    private void rewriteIfAllowed() {
        if (fileDirty && clock.nowMs() < writeRetryAt) {
            return;
        }
        rewrite();
    }

    /** Writes the live state to a temporary file and renames it over the queue file. */
    private void rewrite() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 2; i++) {
            // handed out and not yet acknowledged counts are written too: they are not lost by a restart
            long count = dropCount[i] + flightCount[i];
            if (count > 0) {
                long from = dropFrom[i];
                if (flightFrom[i] > 0 && (from == 0 || flightFrom[i] < from)) {
                    from = flightFrom[i];
                }
                sb.append(line('M', REASONS[i] + " " + count + " " + from + " " + Math.max(dropTo[i], flightTo[i])));
            }
        }
        for (Record r : records) {
            sb.append(recordLine(r));
        }
        byte[] b = sb.toString().getBytes(StandardCharsets.UTF_8);
        File tmp = new File(file.getPath() + ".tmp");
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(b);
                out.getFD().sync();
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            fileBytes = b.length;
            fileDirty = false;
            rewrites++;
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            failedWrite();
        }
    }

    private void load() {
        byte[] data;
        try {
            data = readTail(file, 8 * maxBytes);
        } catch (IOException e) {
            data = null;
        }
        if (data == null) {
            fileBytes = 0;
            return;
        }
        boolean clean = true;
        long corruptLines = 0;
        int pos = 0;
        boolean first = true;
        // readTail may have cut the first line in half; the length check below tells.
        while (pos < data.length) {
            int nl = indexOf(data, (byte) '\n', pos);
            int end = nl < 0 ? data.length : nl;
            int res = parseLine(data, pos, end);
            if (res == 0) {
                // bad line
                if (!(first && partialStart)) {
                    corruptLines++;
                }
                clean = false;
            }
            if (nl < 0) {
                clean = false; // no line end: the last line was cut or the file was not closed
            }
            first = false;
            pos = end + 1;
        }
        partialStart = false;
        // limits may have become smaller since the file was written
        long dropped = trimToLimits()[0];
        if (corruptLines > 0) {
            addDrop(1, corruptLines, 0, 0);
        }
        fileBytes = data.length;
        if (!clean || dropped > 0 || fileBytes > 2 * maxBytes || records.isEmpty() && fileBytes > 0) {
            rewrite();
        }
    }

    private boolean partialStart;

    private static int indexOf(byte[] data, byte b, int from) {
        for (int i = from; i < data.length; i++) {
            if (data[i] == b) {
                return i;
            }
        }
        return -1;
    }

    /** Applies one line to memory. Returns 1 when valid, 0 when not. */
    private int parseLine(byte[] data, int start, int end) {
        // "K crc body": kind, space, 8 hex digits, space, body
        if (end - start < 12 || data[start + 1] != ' ' || data[start + 10] != ' ') {
            return 0;
        }
        long expected;
        try {
            expected = Long.parseLong(new String(data, start + 2, 8, StandardCharsets.US_ASCII), 16);
        } catch (NumberFormatException e) {
            return 0;
        }
        CRC32 crc = new CRC32();
        crc.update(data, start + 11, end - start - 11);
        if (crc.getValue() != expected) {
            return 0;
        }
        String body = new String(data, start + 11, end - start - 11, StandardCharsets.UTF_8);
        try {
            switch ((char) data[start]) {
                case 'R': {
                    int sp = body.indexOf(' ');
                    long ts = Long.parseLong(body.substring(0, sp));
                    String json = body.substring(sp + 1);
                    if (json.isEmpty()) {
                        return 0;
                    }
                    Record r = new Record(json, ts);
                    records.addLast(r);
                    liveBytes += r.bytes;
                    return 1;
                }
                case 'T': {
                    long n = Long.parseLong(body);
                    for (long i = 0; i < n && !records.isEmpty(); i++) {
                        liveBytes -= records.pollFirst().bytes;
                    }
                    return 1;
                }
                case 'Z': {
                    String[] f = body.split(" ");
                    int i = REASONS[0].equals(f[0]) ? 0 : REASONS[1].equals(f[0]) ? 1 : -1;
                    if (i < 0 || f.length > 2) {
                        return 0;
                    }
                    // no count: the older form, everything of that reason
                    long acknowledged = f.length == 2 ? Long.parseLong(f[1]) : Long.MAX_VALUE;
                    dropCount[i] = Math.max(0, dropCount[i] - acknowledged);
                    if (dropCount[i] == 0) {
                        dropFrom[i] = 0;
                        dropTo[i] = 0;
                    }
                    return 1;
                }
                case 'M': {
                    String[] f = body.split(" ");
                    int i = REASONS[0].equals(f[0]) ? 0 : REASONS[1].equals(f[0]) ? 1 : -1;
                    if (i < 0) {
                        return 0;
                    }
                    addDrop(i, Long.parseLong(f[1]), Long.parseLong(f[2]), Long.parseLong(f[3]));
                    return 1;
                }
                default:
                    return 0;
            }
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private byte[] readTail(File f, long maxRead) throws IOException {
        if (!f.isFile()) {
            return null;
        }
        long len = f.length();
        if (len <= maxRead) {
            return Files.readAllBytes(f.toPath());
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(len - maxRead);
            byte[] b = new byte[(int) maxRead];
            raf.readFully(b);
            partialStart = true;
            return b;
        }
    }
}
