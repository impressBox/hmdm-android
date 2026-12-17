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


package com.hmdm.launcher.impressbox.command.player;

import com.hmdm.launcher.impressbox.command.StateFiles;

import java.io.File;
import java.util.regex.Pattern;

/**
 * The "unhide pending: pkg" marker of restartPlayer HIDE. It is written (atomically) before the player is hidden and
 * cleared after a successful unhide, so a launcher that died in between can unhide the player at its next start.
 */
public final class HiddenPlayerMarker {

    static final String PREFIX = "unhide pending: ";
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");

    private final File file;

    public HiddenPlayerMarker(File file) {
        this.file = file;
    }

    /** True when the marker is on disk. */
    public boolean write(String pkg) {
        return StateFiles.writeAtomic(file, PREFIX + pkg + "\n");
    }

    /** The package that may still be hidden, null when there is no (valid) marker. */
    public String read() {
        String text = StateFiles.read(file);
        if (text == null) {
            return null;
        }
        String line = text.trim();
        if (!line.startsWith(PREFIX)) {
            return null;
        }
        String pkg = line.substring(PREFIX.length()).trim();
        return PACKAGE.matcher(pkg).matches() ? pkg : null;
    }

    /** True when no marker is left. */
    public boolean clear() {
        return !file.exists() || file.delete() || !file.exists();
    }
}
