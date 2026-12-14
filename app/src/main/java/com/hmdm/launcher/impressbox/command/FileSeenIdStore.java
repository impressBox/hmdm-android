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
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The seen ids on disk: the last {@code capacity} ids, oldest dropped first. {@link #addIfAbsent} is one synchronized
 * step: the id is on disk before it returns true, and when the disk refuses the write it returns false (the command
 * is then treated as a duplicate: a replayed command is worse than a lost one). A missing or damaged file is an
 * empty list; lines that are not ids are ignored.
 */
public final class FileSeenIdStore implements SeenIdStore {

    public static final int DEFAULT_CAPACITY = 500;
    private static final Pattern LINE = Pattern.compile("[0-9a-zA-Z-]{1,64}");

    private final File file;
    private final int capacity;
    private final Set<String> ids = new LinkedHashSet<>();

    public FileSeenIdStore(File file) {
        this(file, DEFAULT_CAPACITY);
    }

    public FileSeenIdStore(File file, int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity");
        }
        this.file = file;
        this.capacity = capacity;
        String text = StateFiles.read(file);
        if (text != null) {
            for (String line : text.split("\n")) {
                String id = line.trim();
                if (LINE.matcher(id).matches()) {
                    ids.add(id);
                }
            }
            trim(ids);
        }
    }

    @Override
    public synchronized boolean addIfAbsent(String id) {
        if (id == null || !LINE.matcher(id).matches() || ids.contains(id)) {
            return false;
        }
        Set<String> next = new LinkedHashSet<>(ids);
        next.add(id);
        trim(next);
        StringBuilder sb = new StringBuilder();
        for (String s : next) {
            sb.append(s).append('\n');
        }
        if (!StateFiles.writeAtomic(file, sb.toString())) {
            return false;
        }
        ids.clear();
        ids.addAll(next);
        return true;
    }

    public synchronized int size() {
        return ids.size();
    }

    private void trim(Set<String> set) {
        Iterator<String> it = set.iterator();
        while (set.size() > capacity && it.hasNext()) {
            it.next();
            it.remove();
        }
    }
}
