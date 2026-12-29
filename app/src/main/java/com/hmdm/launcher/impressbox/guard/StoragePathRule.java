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

import java.io.File;
import java.io.IOException;

/**
 * Path check for file pushes: the target must stay under the storage root after the path is resolved
 * (".." parts and links included), and must not be the root itself. Pure Java, covered by JVM unit tests.
 */
public final class StoragePathRule {

    private StoragePathRule() {
    }

    /** The resolved target when it lies strictly under the root, null otherwise. */
    public static File resolveUnder(File root, String relativePath) {
        if (root == null || relativePath == null || relativePath.indexOf('\0') >= 0) {
            return null;
        }
        File target = new File(root, relativePath);
        return isStrictlyInside(root, target) ? target : null;
    }

    /**
     * The target of a remote-file entry of the HMDM configuration, or null when it is refused. A path that starts with
     * {@code //} names an absolute path, any other path is relative to the external storage root. The resolved target
     * (".." parts and links included) must lie strictly under {@code externalRoot} and must not be, or lie under,
     * any of {@code forbiddenDirs} (the app's own data directories, which hold the command state).
     */
    public static File resolveRemoteFile(File externalRoot, String path, File... forbiddenDirs) {
        if (externalRoot == null || path == null || path.isEmpty() || path.indexOf('\0') >= 0) {
            return null;
        }
        File target = path.startsWith("//") ? new File(path.substring(1)) : new File(externalRoot, path);
        if (!isStrictlyInside(externalRoot, target)) {
            return null;
        }
        try {
            File canonical = target.getCanonicalFile();
            if (forbiddenDirs != null) {
                for (File forbidden : forbiddenDirs) {
                    if (forbidden != null && isInsideOrSame(forbidden, canonical)) {
                        return null;
                    }
                }
            }
            return canonical;
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean isInsideOrSame(File dir, File target) throws IOException {
        String d = dir.getCanonicalPath();
        String t = target.getCanonicalPath();
        return t.equals(d) || t.startsWith(d.endsWith(File.separator) ? d : d + File.separator);
    }

    public static boolean isStrictlyInside(File root, File target) {
        try {
            String rootPath = root.getCanonicalPath();
            String targetPath = target.getCanonicalPath();
            if (!rootPath.endsWith(File.separator)) {
                rootPath = rootPath + File.separator;
            }
            return targetPath.startsWith(rootPath) && targetPath.length() > rootPath.length();
        } catch (IOException e) {
            return false;
        }
    }
}
