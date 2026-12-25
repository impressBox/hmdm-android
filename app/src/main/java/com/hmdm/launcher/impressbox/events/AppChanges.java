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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Small decisions for the application events. Pure Java. */
public final class AppChanges {

    private AppChanges() {
    }

    public static final String INSTALLED = "installed";
    public static final String UPDATED = "updated";

    /** previousVersion null (empty) means the package was not on the device before the install. */
    public static String classify(String previousVersion) {
        return previousVersion == null || previousVersion.isEmpty() ? INSTALLED : UPDATED;
    }

    /** install for a package that was not there, update for one that was. */
    public static String operation(String previousVersion) {
        return INSTALLED.equals(classify(previousVersion)) ? "install" : "update";
    }

    /**
     * An install finished without its completion being heard: it succeeded when the package is on the device and
     * was written since the attempt began. Times are the package's last update times, null when not installed.
     */
    public static boolean changed(Long updatedBefore, Long updatedNow) {
        return updatedNow != null && !updatedNow.equals(updatedBefore);
    }

    /** The install attempts in flight, so that each one is reported once however many times it is heard. */
    public static final class Attempts<V> {
        private final Map<String, V> open = new HashMap<>();
        private final Set<String> reported = new HashSet<>();

        public synchronized void begin(String pkg, V attempt) {
            reported.remove(pkg);
            open.put(pkg, attempt);
        }

        /** For a completion nobody heard: the open attempt, or null when there is nothing left to report. */
        public synchronized V take(String pkg) {
            V attempt = open.remove(pkg);
            if (attempt != null) {
                reported.add(pkg);
            }
            return attempt;
        }

        /**
         * For a completion heard from the installer: null when it was reported already. A completion with no
         * attempt known (begun before a restart) is still reported, once.
         */
        public synchronized Claim<V> claim(String pkg) {
            V attempt = open.remove(pkg);
            return reported.add(pkg) ? new Claim<>(attempt) : null;
        }
    }

    public static final class Claim<V> {
        /** Null when the start of the attempt is not known. */
        public final V attempt;

        Claim(V attempt) {
            this.attempt = attempt;
        }
    }

    /** Counts the attempts of one package and target version: 1 for the first try. A success starts over. */
    public static final class AttemptCounter {
        private final Map<String, Integer> counts = new HashMap<>();

        public synchronized int next(String pkg, String target) {
            String k = key(pkg, target);
            Integer c = counts.get(k);
            int n = c == null ? 1 : c + 1;
            counts.put(k, n);
            return n;
        }

        public synchronized void reset(String pkg) {
            counts.keySet().removeIf(k -> k.startsWith(pkg + "|"));
        }

        private static String key(String pkg, String target) {
            return pkg + "|" + (target == null ? "" : target);
        }
    }
}
