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

import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.StateFiles;

import java.io.File;

/**
 * When HMDM last answered (a configuration update or a device info upload that succeeded), as a point in this boot's
 * uptime, kept on disk so a launcher restart inside the same boot does not forget it. The dead-man rule counts silence
 * by uptime only: a power-off or a clock that moved is no silence. After a new boot the silence counts from the start
 * of that boot. A first read with nothing recorded starts the clock now. Written at most once a minute. Pure Java.
 */
public final class HmdmContactStore {

    private static final long WRITE_EVERY_MS = 60_000;

    private final File file;
    private boolean loaded;
    private boolean has;
    private long bootCount = -1;
    private long elapsedMs;
    private long wallMs;
    private long lastWriteElapsed = -1;

    public HmdmContactStore(File file) {
        this.file = file;
    }

    /** HMDM answered at {@code now}. A snapshot without uptime is ignored. */
    public synchronized void touch(BootSnapshot now) {
        if (now.elapsedMs < 0) {
            return;
        }
        load();
        remember(now);
        if (lastWriteElapsed >= 0 && now.elapsedMs >= lastWriteElapsed && now.elapsedMs - lastWriteElapsed < WRITE_EVERY_MS) {
            return;
        }
        save(now);
    }

    /** Milliseconds of this boot since HMDM last answered, or since the boot began when it did not answer in this boot. */
    public synchronized long silenceMs(BootSnapshot now) {
        if (now.elapsedMs < 0) {
            return 0;
        }
        load();
        if (!has) {
            remember(now);
            save(now);
            return 0;
        }
        // with both boot counts known the count alone says whether this is a new boot; a wall-clock step is no boot
        if (BootSnapshot.confirmedBy(bootCount, elapsedMs, wallMs, now) != null || elapsedMs > now.elapsedMs) {
            return now.elapsedMs;
        }
        return now.elapsedMs - elapsedMs;
    }

    private void remember(BootSnapshot now) {
        has = true;
        bootCount = now.bootCount;
        elapsedMs = now.elapsedMs;
        wallMs = now.wallMs;
    }

    private void save(BootSnapshot now) {
        if (StateFiles.writeAtomic(file, "v2 " + bootCount + " " + elapsedMs + " " + wallMs)) {
            lastWriteElapsed = now.elapsedMs;
        }
    }

    private void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        String text = StateFiles.read(file);
        if (text == null) {
            return;
        }
        String[] p = text.trim().split(" ");
        if (p.length != 4 || !"v2".equals(p[0])) {
            return; // an older format or a damaged file: start again
        }
        try {
            bootCount = Long.parseLong(p[1]);
            elapsedMs = Long.parseLong(p[2]);
            wallMs = Long.parseLong(p[3]);
            has = elapsedMs >= 0;
        } catch (NumberFormatException e) {
            has = false;
        }
    }
}
