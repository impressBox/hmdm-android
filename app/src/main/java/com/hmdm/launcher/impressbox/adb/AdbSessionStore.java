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

package com.hmdm.launcher.impressbox.adb;

import com.hmdm.launcher.impressbox.command.StateFiles;

import java.io.File;

/** The session record as one small file, written whole and swapped in (a crash leaves the old or the new one). */
public final class AdbSessionStore {

    private final File file;

    public AdbSessionStore(File file) {
        this.file = file;
    }

    /** The saved session, null when there is none or the file is damaged (a damaged file means no session). */
    public AdbSessionRecord load() {
        String text = StateFiles.read(file);
        return text == null ? null : AdbSessionRecord.fromJson(text);
    }

    /** True when the record is on disk. */
    public boolean save(AdbSessionRecord record) {
        return StateFiles.writeAtomic(file, record.toJson());
    }

    public void clear() {
        if (file.exists() && !file.delete()) {
            // cannot delete: an empty file reads as "no session"
            StateFiles.writeAtomic(file, "");
        }
    }
}
