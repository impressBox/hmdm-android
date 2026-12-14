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

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;

/** Bounded in-memory store: the oldest id is dropped when the limit is reached. For tests. */
public final class InMemorySeenIdStore implements SeenIdStore {

    public static final int DEFAULT_CAPACITY = 500;

    private final int capacity;
    private final Set<String> ids = new LinkedHashSet<>();

    public InMemorySeenIdStore() {
        this(DEFAULT_CAPACITY);
    }

    public InMemorySeenIdStore(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity");
        }
        this.capacity = capacity;
    }

    @Override
    public synchronized boolean addIfAbsent(String id) {
        if (ids.contains(id)) {
            return false;
        }
        ids.add(id);
        if (ids.size() > capacity) {
            Iterator<String> it = ids.iterator();
            it.next();
            it.remove();
        }
        return true;
    }

    public synchronized int size() {
        return ids.size();
    }

    public synchronized Set<String> snapshot() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(ids));
    }
}
