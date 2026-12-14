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

package com.hmdm.launcher.impressbox.netguard;

import com.hmdm.launcher.impressbox.command.StateFiles;

import java.io.File;

/** The one pending record of the network guard, in files/impressbox/netguard/pending.json. */
public final class GuardStore {

    private final File file;

    public GuardStore(File file) {
        this.file = file;
    }

    /** True when a file is there, usable or not. */
    public boolean exists() {
        return file.isFile();
    }

    /** The record, null when there is none or the file is not usable. */
    public GuardRecord read() {
        String text = StateFiles.read(file);
        return text == null ? null : GuardRecord.fromJson(text);
    }

    /** True when the record is on disk. */
    public boolean write(GuardRecord record) {
        return StateFiles.writeAtomic(file, record.toJson());
    }

    public void clear() {
        if (file.isFile() && !file.delete()) {
            // a file that cannot be removed would make the next start restore again; an empty overwrite is not a record
            StateFiles.writeAtomic(file, "{}");
        }
    }
}
