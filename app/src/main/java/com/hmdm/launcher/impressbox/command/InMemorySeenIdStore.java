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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Seen ids with their expiry, in memory. An id is dropped only when its expiry (plus the clock tolerance) is behind
 * the server clock, never because the store is full: a full store refuses new ids ({@link Add#FULL}). Subclasses
 * persist the state through {@link #save}.
 */
public class InMemorySeenIdStore implements SeenIdStore {

    /** More than the rate limits of all commands let through in the longest lifetime of an envelope plus tolerance. */
    public static final int DEFAULT_CAPACITY = 1000;

    /**
     * An id is kept until its expiry plus the clock tolerance plus the margin of {@link ServerClock}: the clock may be
     * set back by a slew (and a restart may lose a few minutes of the stored maximum), so an id forgotten at the
     * edge could otherwise become valid again.
     */
    static final long KEEP_AFTER_EXPIRY_SECONDS = CommandVerifier.CLOCK_SKEW_SECONDS + ServerClock.REPLAY_MARGIN_SECONDS;

    /** Expiry of an id read from an old file that did not record one. */
    static final long UNKNOWN_EXPIRY = -1;
    /** Such an id is kept this long from the first add after the start: the longest lifetime plus the tolerance. */
    static final long UNKNOWN_EXPIRY_KEEP_SECONDS =
            CommandVerifier.MAX_LIFETIME_SECONDS + KEEP_AFTER_EXPIRY_SECONDS;

    protected final int capacity;
    protected final Map<String, Long> ids = new LinkedHashMap<>();
    protected long mark;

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
    public synchronized Add add(String id, long iat, long exp, long nowSeconds) {
        if (!acceptsId(id)) {
            return Add.UNSAVED;
        }
        prune(nowSeconds);
        if (ids.containsKey(id)) {
            return Add.DUPLICATE;
        }
        if (ids.size() >= capacity) {
            return Add.FULL;
        }
        Map<String, Long> next = new LinkedHashMap<>(ids);
        next.put(id, exp);
        long nextMark = Math.max(mark, iat);
        if (!save(next, nextMark)) {
            return Add.UNSAVED;
        }
        ids.clear();
        ids.putAll(next);
        mark = nextMark;
        return Add.ADDED;
    }

    @Override
    public synchronized long iatMark() {
        return mark;
    }

    public synchronized int size() {
        return ids.size();
    }

    public synchronized Set<String> snapshot() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(ids.keySet()));
    }

    /** Whether the id may be stored at all. */
    protected boolean acceptsId(String id) {
        return id != null && !id.isEmpty();
    }

    /** Writes the state that {@link #add} is about to make current; false when it could not be made durable. */
    protected boolean save(Map<String, Long> next, long nextMark) {
        return true;
    }

    private void prune(long now) {
        java.util.Iterator<Map.Entry<String, Long>> it = ids.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> e = it.next();
            if (e.getValue() == UNKNOWN_EXPIRY) {
                e.setValue(now + UNKNOWN_EXPIRY_KEEP_SECONDS);
            } else if (e.getValue() + KEEP_AFTER_EXPIRY_SECONDS < now) {
                it.remove();
            }
        }
    }
}
