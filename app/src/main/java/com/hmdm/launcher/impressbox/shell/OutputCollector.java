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

import java.util.Arrays;

/**
 * Collects the output of a command up to a cap: the first {@code max} bytes are kept, the rest is only counted. The
 * last {@link #TAIL} bytes are remembered too, so the exit marker of a legacy shell can be found after the cap.
 * Pure Java, not thread safe.
 */
public final class OutputCollector {

    public static final int TAIL = 64;

    private final int max;
    private byte[] kept;
    private int keptLen;
    private long total;
    private final byte[] tail = new byte[TAIL];
    private int tailLen;

    public OutputCollector(int maxBytes) {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes");
        }
        this.max = maxBytes;
        this.kept = new byte[Math.min(maxBytes, 4096)];
    }

    public void append(byte[] b, int off, int len) {
        if (len <= 0) {
            return;
        }
        total += len;
        int room = max - keptLen;
        if (room > 0) {
            int n = Math.min(room, len);
            if (keptLen + n > kept.length) {
                kept = Arrays.copyOf(kept, (int) Math.min((long) max, Math.max((long) keptLen + n, kept.length * 2L)));
            }
            System.arraycopy(b, off, kept, keptLen, n);
            keptLen += n;
        }
        // tail: the last TAIL bytes of everything so far
        if (len >= TAIL) {
            System.arraycopy(b, off + len - TAIL, tail, 0, TAIL);
            tailLen = TAIL;
        } else {
            int keep = Math.min(tailLen, TAIL - len);
            if (keep > 0) {
                System.arraycopy(tail, tailLen - keep, tail, 0, keep);
            }
            System.arraycopy(b, off, tail, keep, len);
            tailLen = keep + len;
        }
    }

    /** The bytes kept (at most the cap). */
    public byte[] bytes() {
        return Arrays.copyOf(kept, keptLen);
    }

    /** Everything that was appended, kept or not. */
    public long totalBytes() {
        return total;
    }

    public boolean truncated() {
        return total > keptLen;
    }

    /** The last bytes seen (at most {@link #TAIL}). */
    public byte[] tail() {
        return Arrays.copyOf(tail, tailLen);
    }

    /** Takes the last {@code n} bytes back (the exit marker of a legacy shell). */
    public void dropTrailing(int n) {
        if (n <= 0) {
            return;
        }
        n = (int) Math.min(n, total);
        total -= n;
        if (keptLen > total) {
            keptLen = (int) total;
        }
        tailLen = Math.max(0, tailLen - n);
    }
}
