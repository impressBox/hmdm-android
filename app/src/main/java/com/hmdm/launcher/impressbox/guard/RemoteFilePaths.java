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
package com.hmdm.launcher.impressbox.guard;

import android.content.Context;
import android.os.Build;
import android.os.Environment;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.util.RemoteLogger;

import java.io.File;

/**
 * Android side of {@link StoragePathRule#resolveRemoteFile}: the remote files of the HMDM configuration may only
 * land under the external storage, never in the launcher's own data directories (credential-protected and
 * device-protected), where the command state lives. A refused entry is logged and skipped; the rest of the
 * configuration update goes on.
 */
public final class RemoteFilePaths {

    private RemoteFilePaths() {
    }

    /** The file of the entry, or null (and a log line) when the rule refuses the path. */
    public static File resolve(Context context, String path) {
        File file = StoragePathRule.resolveRemoteFile(Environment.getExternalStorageDirectory(), path,
                ownDataDirs(context));
        if (file == null) {
            RemoteLogger.log(context, Const.LOG_WARN, "Remote file refused (outside the external storage or inside "
                    + "the launcher's own data): " + path);
        }
        return file;
    }

    static File[] ownDataDirs(Context context) {
        File own = parentOf(context.getFilesDir());
        File deviceProtected = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                deviceProtected = parentOf(context.createDeviceProtectedStorageContext().getFilesDir());
            }
        } catch (RuntimeException e) {
            // the device-protected directory is then not known; the own data directory is still refused
        }
        return new File[] {own, deviceProtected};
    }

    private static File parentOf(File filesDir) {
        return filesDir == null ? null : filesDir.getParentFile();
    }
}
