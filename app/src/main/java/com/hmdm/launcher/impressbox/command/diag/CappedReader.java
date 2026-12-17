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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Reads a stream (an ANR trace, logcat output) up to a byte cap. Pure. */
public final class CappedReader {

    private CappedReader() {
    }

    /**
     * The first {@code capBytes} bytes of the stream as UTF-8 text. When there was more, a last line says so.
     * The rest of the stream is not read. An I/O error ends the text with a line that says so; it never throws.
     */
    public static String read(InputStream in, int capBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(capBytes, 8192));
        byte[] buf = new byte[4096];
        boolean more = false;
        String error = null;
        try {
            while (true) {
                int room = capBytes - out.size();
                if (room <= 0) {
                    more = in.read() >= 0;
                    break;
                }
                int n = in.read(buf, 0, Math.min(buf.length, room));
                if (n < 0) {
                    break;
                }
                out.write(buf, 0, n);
            }
        } catch (IOException | RuntimeException e) {
            error = e.getClass().getSimpleName();
        }
        // a cap can fall inside a multi-byte character: decode, then drop the broken last character
        String s = new String(out.toByteArray(), StandardCharsets.UTF_8);
        if (more && s.endsWith("�")) {
            s = s.substring(0, s.length() - 1);
        }
        StringBuilder sb = new StringBuilder(s);
        if (more) {
            sb.append(s.endsWith("\n") || s.isEmpty() ? "" : "\n").append("[cut at ").append(capBytes).append(" bytes]\n");
        }
        if (error != null) {
            sb.append(s.endsWith("\n") || s.isEmpty() ? "" : "\n").append("[read failed: ").append(error).append("]\n");
        }
        return sb.toString();
    }
}
