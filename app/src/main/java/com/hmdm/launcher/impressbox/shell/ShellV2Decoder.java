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

/**
 * Decodes the stream of the ADB "shell,v2" service: packets of one id byte, a 32-bit little-endian length and the data.
 * The bytes arrive in WRTE blocks that may cut a packet anywhere, so the decoder keeps its state between calls.
 * Pure Java.
 */
public final class ShellV2Decoder {

    public static final int STDIN = 0;
    public static final int STDOUT = 1;
    public static final int STDERR = 2;
    public static final int EXIT = 3;
    public static final int CLOSE_STDIN = 4;
    /** A packet longer than this is a broken stream. */
    public static final int MAX_PACKET = 1024 * 1024;

    public interface Sink {
        /** Data of stdout (1) or stderr (2). */
        void data(int id, byte[] buf, int off, int len);

        /** The exit code (packet 3). */
        void exit(int code);
    }

    private final Sink sink;
    private final byte[] head = new byte[5];
    private int headLen;
    private int id;
    private int remaining;
    private boolean inBody;
    private byte[] exitBuf;
    private int exitLen;

    public ShellV2Decoder(Sink sink) {
        this.sink = sink;
    }

    /** @throws IllegalStateException when the stream is not a shell v2 stream */
    public void feed(byte[] buf, int off, int len) {
        int p = off;
        int end = off + len;
        while (p < end) {
            if (!inBody) {
                while (headLen < 5 && p < end) {
                    head[headLen++] = buf[p++];
                }
                if (headLen < 5) {
                    return;
                }
                id = head[0] & 0xff;
                long n = (head[1] & 0xffL) | (head[2] & 0xffL) << 8 | (head[3] & 0xffL) << 16 | (head[4] & 0xffL) << 24;
                if (n > MAX_PACKET) {
                    throw new IllegalStateException("shell packet of " + n + " bytes");
                }
                remaining = (int) n;
                headLen = 0;
                inBody = true;
                exitLen = 0;
                exitBuf = id == EXIT ? new byte[Math.max(remaining, 1)] : null;
                if (remaining == 0) {
                    finishPacket();
                    continue;
                }
            }
            int n = Math.min(remaining, end - p);
            if (id == STDOUT || id == STDERR) {
                sink.data(id, buf, p, n);
            } else if (id == EXIT) {
                System.arraycopy(buf, p, exitBuf, exitLen, n);
                exitLen += n;
            }
            p += n;
            remaining -= n;
            if (remaining == 0) {
                finishPacket();
            }
        }
    }

    private void finishPacket() {
        if (id == EXIT && exitBuf != null && exitLen > 0) {
            sink.exit(exitBuf[0] & 0xff);
        }
        inBody = false;
        exitBuf = null;
    }
}
