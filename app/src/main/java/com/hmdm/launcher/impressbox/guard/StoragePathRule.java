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
