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
import java.util.Map;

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
