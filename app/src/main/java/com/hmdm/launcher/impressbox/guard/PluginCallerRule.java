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

/**
 * Who may read or write launcher preferences through the exported plugin service. A plugin may handle the
 * preferences of its own package only: the package must exist, belong to the calling UID, and not be the launcher.
 * Pure Java, covered by JVM unit tests.
 */
public final class PluginCallerRule {

    public static final int UID_UNKNOWN = -1;

    private PluginCallerRule() {
    }

    /**
     * @param targetPackage the package whose preferences are asked for
     * @param ownPackage    the launcher's own package
     * @param callerUid     Binder.getCallingUid()
     * @param targetUid     the UID of targetPackage, or UID_UNKNOWN when it is not installed
     */
    public static boolean mayAccess(String targetPackage, String ownPackage, int callerUid, int targetUid) {
        if (targetPackage == null || targetPackage.isEmpty() || ownPackage == null) {
            return false;
        }
        if (targetPackage.equals(ownPackage)) {
            return false;
        }
        if (callerUid < 0 || targetUid < 0) {
            return false;
        }
        return callerUid == targetUid;
    }
}
