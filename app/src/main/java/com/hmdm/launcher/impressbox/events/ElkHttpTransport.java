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

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** POST of one gzip NDJSON batch, as the player sends it (docs/launcher-events.md, "Transport"). Plain java.net. */
public final class ElkHttpTransport implements ElkUploader.Transport {
    private final String url;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    public ElkHttpTransport(String url, int connectTimeoutMs, int readTimeoutMs) {
        this.url = url;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    @Override
    public int post(byte[] gzipBody) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(connectTimeoutMs);
            c.setReadTimeout(readTimeoutMs);
            c.setRequestMethod("POST");
            c.setInstanceFollowRedirects(false);
            c.setDoOutput(true);
            c.setUseCaches(false);
            c.setRequestProperty("Content-Type", "application/x-ndjson");
            c.setRequestProperty("Content-Encoding", "gzip");
            c.setFixedLengthStreamingMode(gzipBody.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(gzipBody);
            }
            int code = c.getResponseCode();
            drain(code >= 400 ? c.getErrorStream() : c.getInputStream());
            return code;
        } finally {
            c.disconnect();
        }
    }

    private static void drain(java.io.InputStream in) {
        if (in == null) {
            return;
        }
        try (java.io.InputStream s = in) {
            byte[] buf = new byte[1024];
            long total = 0;
            int n;
            while ((n = s.read(buf)) >= 0 && (total += n) < 65536) {
                // the answer is not used; read it so the connection can be reused
            }
        } catch (IOException ignored) {
            // the status is already known
        }
    }
}
