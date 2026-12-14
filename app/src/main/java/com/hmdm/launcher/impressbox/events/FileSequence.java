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
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Sequence kept in a small file (written through a temporary file, so a crash never leaves it half written). */
public final class FileSequence implements Sequence {
    private final File file;
    private long last;

    public FileSequence(File file) {
        this.file = file;
        this.last = read(file);
    }

    @Override
    public synchronized long next() {
        last++;
        try {
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(Long.toString(last).getBytes(StandardCharsets.US_ASCII));
            }
            Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // The counter still grows in memory; after a restart it may repeat a number, which is harmless.
        }
        return last;
    }

    private static long read(File file) {
        try {
            String s = new String(Files.readAllBytes(file.toPath()), StandardCharsets.US_ASCII).trim();
            long v = Long.parseLong(s);
            return Math.max(v, 0);
        } catch (IOException | NumberFormatException e) {
            return 0;
        }
    }
}
