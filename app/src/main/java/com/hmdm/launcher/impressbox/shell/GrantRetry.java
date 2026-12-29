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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * Spacing of the launcher's self-grant attempts. The time of an attempt is written to storage before the grant runs,
 * so a grant that restarts or kills the process cannot start again at once after the restart. Pure Java; the storage is
 * given.
 */
public final class GrantRetry {

    public interface Store {
        /** Time of the last attempt in ms, 0 when none. */
        long read();

        void write(long ms) throws IOException;
    }

    public static final long RETRY_MS = 10 * 60 * 1000;

    private final Store store;
    private final long retryMs;

    public GrantRetry(Store store, long retryMs) {
        this.store = store;
        this.retryMs = retryMs;
    }

    /**
     * True when an attempt may start now; the time is stored first. False while the pause runs, or when the time could
     * not be stored (no attempt without the guard).
     */
    public synchronized boolean begin(long nowMs) {
        long last = store.read();
        // a clock that went back past the stored time does not block for good
        if (last > 0 && nowMs >= last && nowMs - last < retryMs) {
            return false;
        }
        try {
            store.write(nowMs);
        } catch (IOException e) {
            return false;
        }
        return true;
    }

    /** One decimal number in a file, replaced through a temporary file. A damaged file counts as its modification time. */
    public static final class FileStore implements Store {
        private final File file;

        public FileStore(File file) {
            this.file = file;
        }

        @Override
        public long read() {
            if (!file.isFile()) {
                return 0;
            }
            try {
                String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
                return Long.parseLong(text);
            } catch (IOException | NumberFormatException e) {
                return file.lastModified();
            }
        }

        @Override
        public void write(long ms) throws IOException {
            File dir = file.getAbsoluteFile().getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
                throw new IOException("cannot create the directory");
            }
            File tmp = new File(file.getPath() + ".tmp");
            Files.write(tmp.toPath(), Long.toString(ms).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
