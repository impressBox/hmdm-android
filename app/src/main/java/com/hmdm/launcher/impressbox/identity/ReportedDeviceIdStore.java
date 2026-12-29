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
package com.hmdm.launcher.impressbox.identity;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * The deviceId the player reported (P5.2), kept in one small file so it survives a launcher restart and a reboot, and is there
 * before the player has started. Format: line 1 the id, line 2 the time it was stored (epoch millis, for diagnostics only).
 * Written whole and swapped in with a rename, so a crash leaves the old or the new file, never half. A file whose id fails
 * validation reads as "nothing reported". Pure Java.
 */
public final class ReportedDeviceIdStore {

    private final File file;

    public ReportedDeviceIdStore(File file) {
        this.file = file;
    }

    /** The stored id, or null when there is none, the file is unreadable or the id is not valid. */
    public String read() {
        try {
            if (!file.isFile()) {
                return null;
            }
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            String id = text.split("\\n", -1)[0];
            return PlayerDeviceId.validReported(id) ? id : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Stores a valid id. Returns false, and writes nothing, for an invalid id or when the disk refuses. Writing the id that is
     * already stored leaves the file alone.
     */
    public boolean write(String id, long nowMillis) {
        if (!PlayerDeviceId.validReported(id)) {
            return false;
        }
        if (id.equals(read())) {
            return true;
        }
        try {
            File dir = file.getAbsoluteFile().getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
                return false;
            }
            File tmp = new File(dir, file.getName() + ".tmp");
            Files.write(tmp.toPath(), (id + "\n" + nowMillis + "\n").getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE,
                    StandardOpenOption.SYNC);
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
