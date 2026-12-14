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

package com.hmdm.launcher.impressbox.command;

import java.io.File;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The seen ids and the {@code iat} high-water mark on disk. {@link #add} is one synchronized step: the state is on
 * disk before it returns {@link Add#ADDED}, and when the disk refuses the write the id counts as a replay
 * ({@link Add#UNSAVED}: a replayed command is worse than a lost one). The file is written whole and swapped in
 * atomically. A missing or damaged file is an empty list; lines that are not ids are ignored. A line of the old format
 * (id only, no expiry) is kept for the longest lifetime of an envelope from the first add after the start.
 */
public final class FileSeenIdStore extends InMemorySeenIdStore {

    private static final Pattern LINE = Pattern.compile("[0-9a-zA-Z-]{1,64}");
    private static final String MARK_PREFIX = "#iatMark\t";

    private final File file;

    public FileSeenIdStore(File file) {
        this(file, DEFAULT_CAPACITY);
    }

    public FileSeenIdStore(File file, int capacity) {
        super(capacity);
        this.file = file;
        String text = StateFiles.read(file);
        if (text == null) {
            return;
        }
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith(MARK_PREFIX)) {
                long m = parseLong(line.substring(MARK_PREFIX.length()).trim(), 0);
                mark = m >= ServerClock.MIN_SECONDS && m < ServerClock.MAX_SECONDS ? m : 0;
                continue;
            }
            int tab = line.indexOf('\t');
            String id = tab < 0 ? line : line.substring(0, tab);
            if (LINE.matcher(id).matches()) {
                long exp = tab < 0 ? UNKNOWN_EXPIRY : parseLong(line.substring(tab + 1).trim(), UNKNOWN_EXPIRY);
                ids.put(id, exp);
            }
        }
    }

    @Override
    protected boolean acceptsId(String id) {
        return id != null && LINE.matcher(id).matches();
    }

    @Override
    protected boolean save(Map<String, Long> next, long nextMark) {
        StringBuilder sb = new StringBuilder();
        sb.append(MARK_PREFIX).append(nextMark).append('\n');
        for (Map.Entry<String, Long> e : next.entrySet()) {
            sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        }
        return StateFiles.writeAtomic(file, sb.toString());
    }

    private static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
