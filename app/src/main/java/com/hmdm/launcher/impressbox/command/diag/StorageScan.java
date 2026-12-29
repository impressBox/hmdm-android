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

package com.hmdm.launcher.impressbox.command.diag;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Sizes of the folders directly under a root, with a time and file-count budget. Plain java.io, no Android. */
public final class StorageScan {

    public interface Clock {
        long nowMs();
    }

    private final Clock clock;
    private final long deadlineMs;
    private final int maxFiles;
    private int files;

    public StorageScan(Clock clock, long budgetMs, int maxFiles) {
        this.clock = clock;
        this.deadlineMs = clock.nowMs() + budgetMs;
        this.maxFiles = maxFiles;
    }

    /** One entry per readable child folder of root (and one for loose files, "root/ (files)"), partial when the budget ran out. */
    public List<DiagText.FolderSize> childSizes(File root) {
        List<DiagText.FolderSize> out = new ArrayList<>();
        File[] kids = root.listFiles();
        if (kids == null) {
            return out;
        }
        long loose = 0;
        for (File k : kids) {
            if (isLink(k)) {
                continue;
            }
            if (k.isDirectory()) {
                long[] r = size(k);
                out.add(new DiagText.FolderSize(k.getPath(), r[0], r[1] != 0));
            } else {
                loose += k.length();
                files++;
            }
        }
        if (loose > 0) {
            out.add(new DiagText.FolderSize(new File(root, "(files)").getPath(), loose, false));
        }
        return out;
    }

    /** {bytes, 1 if cut short}. */
    private long[] size(File dir) {
        long total = 0;
        File[] kids = dir.listFiles();
        if (kids == null) {
            return new long[]{0, 0};
        }
        for (File k : kids) {
            if (clock.nowMs() > deadlineMs || files >= maxFiles) {
                return new long[]{total, 1};
            }
            if (isLink(k)) {
                continue;
            }
            files++;
            if (k.isDirectory()) {
                long[] r = size(k);
                total += r[0];
                if (r[1] != 0) {
                    return new long[]{total, 1};
                }
            } else {
                total += k.length();
            }
        }
        return new long[]{total, 0};
    }

    private static boolean isLink(File f) {
        try {
            return java.nio.file.Files.isSymbolicLink(f.toPath());
        } catch (RuntimeException e) {
            return false;
        }
    }
}
