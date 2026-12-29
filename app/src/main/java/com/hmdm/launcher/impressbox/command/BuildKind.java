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

package com.hmdm.launcher.impressbox.command;

/**
 * Which kind of build runs the verifier. It decides which key ids the key ring accepts.
 * <ul>
 * <li>RELEASE: {@code prod-} keys.</li>
 * <li>LAB: {@code lab-} keys.</li>
 * <li>UNIT_TEST: every prefix, including {@code test-}. It exists only for JVM tests: {@link #fromConfig(String)}
 * never returns it, so no APK can be configured into it.</li>
 * </ul>
 */
public enum BuildKind {
    RELEASE, LAB, UNIT_TEST;

    /** Parses the BuildConfig string. Anything unknown is null: the key ring then holds no key at all. */
    public static BuildKind fromConfig(String value) {
        if ("release".equals(value)) {
            return RELEASE;
        }
        if ("lab".equals(value)) {
            return LAB;
        }
        return null;
    }

    /**
     * The kind as status and events report it (review-1a L5): release | lab | unit-test, or unknown for a BuildConfig
     * value no kind owns (such a build holds no key).
     */
    public static String statusName(String config) {
        BuildKind k = fromConfig(config);
        return k == null ? "unknown" : k.statusName();
    }

    public String statusName() {
        return this == UNIT_TEST ? "unit-test" : name().toLowerCase(java.util.Locale.ROOT);
    }

    /** Whether a build of this kind accepts keys with this id (by prefix). */
    boolean allowsKid(String kid) {
        if (this == UNIT_TEST) {
            return true;
        }
        if (kid.startsWith("test-")) {
            return false;
        }
        return (this == RELEASE && kid.startsWith("prod-")) || (this == LAB && kid.startsWith("lab-"));
    }
}
