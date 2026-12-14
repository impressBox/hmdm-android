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

package com.hmdm.launcher.impressbox.firstaid;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Action times in a text file, one number per line; keeps the last 20 and only what is under 2 hours old when written. */
public final class FileActionStore implements ActionStore {

    private static final int KEEP = 20;

    private final File file;

    public FileActionStore(File file) {
        this.file = file;
    }

    @Override
    public synchronized long[] load() {
        List<Long> out = new ArrayList<>();
        try {
            if (file.isFile()) {
                for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                    try {
                        out.add(Long.parseLong(line.trim()));
                    } catch (NumberFormatException ignored) {
                        // a damaged line is skipped
                    }
                }
            }
        } catch (IOException e) {
            // unreadable: no history, the caps start from zero
        }
        long[] a = new long[out.size()];
        for (int i = 0; i < a.length; i++) {
            a[i] = out.get(i);
        }
        return a;
    }

    @Override
    public synchronized void append(long wallMs) {
        List<Long> all = new ArrayList<>();
        for (long a : load()) {
            if (wallMs - a < 2 * FirstAidConfig.HOUR_MS) {
                all.add(a);
            }
        }
        all.add(wallMs);
        while (all.size() > KEEP) {
            all.remove(0);
        }
        StringBuilder sb = new StringBuilder();
        for (long a : all) {
            sb.append(a).append('\n');
        }
        try {
            File dir = file.getParentFile();
            if (dir != null) {
                dir.mkdirs();
            }
            Files.write(file.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // not saved: the in-memory count still holds until the launcher restarts
        }
    }
}
