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
 * Rules for the intents that push messages (intent, runApp, broadcast) build: they never target the launcher's own
 * package and never carry the launcher's own extras. Pure Java, covered by JVM unit tests.
 */
public final class PushIntentRule {

    private PushIntentRule() {
    }

    /** True for an extra that belongs to the launcher (com.hmdm.*, com.impressbox.*): dropped from pushed intents. */
    public static boolean isProtectedExtra(String key) {
        return key != null && (key.startsWith("com.hmdm.") || key.startsWith("com.impressbox."));
    }

    /** True when the package is the launcher itself: a pushed intent must not be aimed at it. */
    public static boolean targetsOwnPackage(String targetPackage, String ownPackage) {
        return targetPackage != null && ownPackage != null && targetPackage.trim().equals(ownPackage);
    }
}
