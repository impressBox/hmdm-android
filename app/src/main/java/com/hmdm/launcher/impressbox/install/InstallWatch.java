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
package com.hmdm.launcher.impressbox.install;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The installations one configuration updater is waiting for and the receiver that hears them complete.
 * Overlapping update flows share both. Pure Java.
 */
public final class InstallWatch<R> {

    // Packages being written into an installer session: the session may not exist yet
    private static final Set<String> HANDING_OVER = ConcurrentHashMap.newKeySet();

    // Packages taken off an install list whose download and hand-over have not ended, for every updater
    private static final Set<String> IN_WORK = ConcurrentHashMap.newKeySet();

    // Filled from the download thread, read on the main thread
    private final Map<String, java.io.File> pending = new ConcurrentHashMap<>();
    private R receiver;

    public Map<String, java.io.File> pending() {
        return pending;
    }

    /** Registers a receiver unless one is registered already. */
    public synchronized void listen(Supplier<R> register) {
        if (receiver == null) {
            receiver = register.get();
        }
    }

    /** Unregisters the receiver, but only when no installation is waiting for it. */
    public synchronized void stopIfIdle(Consumer<R> unregister) {
        if (receiver != null && pending.isEmpty()) {
            unregister.accept(receiver);
            receiver = null;
        }
    }

    /**
     * Makes pkg pending and runs the call which creates and commits its installer session. The package is
     * marked before it becomes pending, so that it is never seen as pending without a session and unmarked.
     */
    public void handOver(String pkg, java.io.File file, Runnable install) {
        HANDING_OVER.add(pkg);
        try {
            pending.put(pkg, file);
            install.run();
        } finally {
            HANDING_OVER.remove(pkg);
        }
    }

    /** An application is taken off the install list to be downloaded and installed. */
    public static void taken(String pkg) {
        IN_WORK.add(pkg);
    }

    /** True from taken() until the work ends: a list builder must not add the package again. */
    public static boolean inWork(String pkg) {
        return IN_WORK.contains(pkg);
    }

    /** Runs the whole work on a taken package and releases it however the work ends. */
    public static <T> T work(String pkg, Supplier<T> work) {
        try {
            return work.get();
        } finally {
            IN_WORK.remove(pkg);
        }
    }

    /**
     * Removes and returns the pending installations which have no installer session any more. An installation
     * still being handed over stays. The sessions are read after the pending list, never before it.
     */
    public static <V> Map<String, V> takeFinished(Map<String, V> pending, Supplier<Collection<String>> sessions) {
        Map<String, V> finished = new HashMap<>();
        for (Map.Entry<String, V> e : pending.entrySet()) {
            if (!HANDING_OVER.contains(e.getKey())) {
                finished.put(e.getKey(), e.getValue());
            }
        }
        if (finished.isEmpty()) {
            return finished;
        }
        finished.keySet().removeAll(sessions.get());
        // By key and value: an entry put again since the list was read stays
        finished.entrySet().removeIf(e -> !pending.remove(e.getKey(), e.getValue()));
        return finished;
    }
}
