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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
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

    private final List<File> files;
    private final Consumer<String> log;
    private boolean warnedPartial;

    public FileSeenIdStore(File file) {
        this(file, DEFAULT_CAPACITY);
    }

    public FileSeenIdStore(File file, int capacity) {
        this(Collections.singletonList(file), capacity, null, false);
    }

    /**
     * The state is kept in every given file. On start all copies are read and merged (ids: the later expiry, mark:
     * the maximum). A copy that is missing while another holds state is logged and written again; when none holds
     * state on an {@code enrolled} device that is logged too. A write succeeds when at least one copy is written.
     */
    public FileSeenIdStore(List<File> files, int capacity, Consumer<String> log, boolean enrolled) {
        super(capacity);
        this.files = new ArrayList<>(files);
        this.log = log != null ? log : s -> { };
        int missing = 0;
        for (File f : this.files) {
            String text = StateFiles.read(f);
            if (text == null) {
                missing++;
                continue;
            }
            load(text);
        }
        if (missing > 0 && missing < this.files.size()) {
            this.log.accept("IBCMD replay state: a copy of the seen command ids was missing and is written again");
            save(ids, mark);
        } else if (missing == this.files.size() && enrolled && !this.files.isEmpty()) {
            this.log.accept("IBCMD replay state: the seen command ids are missing on an enrolled device");
        }
    }

    private void load(String text) {
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith(MARK_PREFIX)) {
                long m = parseLong(line.substring(MARK_PREFIX.length()).trim(), 0);
                if (m >= ServerClock.MIN_SECONDS && m < ServerClock.MAX_SECONDS) {
                    mark = Math.max(mark, m);
                }
                continue;
            }
            int tab = line.indexOf('\t');
            String id = tab < 0 ? line : line.substring(0, tab);
            if (LINE.matcher(id).matches()) {
                long exp = tab < 0 ? UNKNOWN_EXPIRY : parseLong(line.substring(tab + 1).trim(), UNKNOWN_EXPIRY);
                Long old = ids.get(id);
                ids.put(id, old == null ? exp : Math.max(old, exp));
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
        boolean any = false;
        boolean all = true;
        for (File f : files) {
            if (StateFiles.writeAtomic(f, sb.toString())) {
                any = true;
            } else {
                all = false;
            }
        }
        if (any && !all && !warnedPartial) {
            warnedPartial = true;
            log.accept("IBCMD seen command ids could not be stored in every copy");
        }
        return any;
    }

    private static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
