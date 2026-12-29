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

import com.hmdm.launcher.impressbox.command.StateFiles;

import java.io.File;

/**
 * "The player's /status has answered at least once", kept for one package and versionCode. A player that never answers
 * (a third-party kiosk app, a build from before the health server) must never be restarted for being silent. A new
 * versionCode starts unarmed again, as does another package. One small file in the first-aid folder.
 */
public final class HealthPortFlag {

    private final File file;
    private String cachedKey;
    private boolean loaded;

    public HealthPortFlag(File file) {
        this.file = file;
    }

    static String key(String pkg, long versionCode) {
        return pkg + " " + versionCode;
    }

    /** True when /status answered before for this package and versionCode. */
    public synchronized boolean seen(String pkg, long versionCode) {
        if (pkg == null) {
            return false;
        }
        String key = key(pkg, versionCode);
        if (!loaded) {
            String text = StateFiles.read(file);
            cachedKey = text == null ? null : text.trim();
            loaded = true;
        }
        return key.equals(cachedKey);
    }

    /** Records the first answer. Writes only when the key changes. */
    public synchronized void markSeen(String pkg, long versionCode) {
        if (pkg == null || seen(pkg, versionCode)) {
            return;
        }
        String key = key(pkg, versionCode);
        StateFiles.writeAtomic(file, key + "\n"); // when this fails the flag still holds for this run
        cachedKey = key;
    }
}
