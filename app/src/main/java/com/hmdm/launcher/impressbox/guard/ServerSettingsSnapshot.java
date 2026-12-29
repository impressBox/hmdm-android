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

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Immutable copy of the application settings the HMDM server sent. The launcher's own gates and settings are read
 * from this copy only, never from the preference map that other apps can write through the plugin API.
 * Pure Java, covered by JVM unit tests.
 */
public final class ServerSettingsSnapshot {

    public static final ServerSettingsSnapshot EMPTY = new ServerSettingsSnapshot(new HashMap<String, String>());

    private final Map<String, String> values;

    private ServerSettingsSnapshot(Map<String, String> values) {
        this.values = Collections.unmodifiableMap(values);
    }

    /** Collects settings one by one; the result no longer shares anything with the caller. */
    public static final class Builder {
        private final Map<String, String> map = new HashMap<>();

        public Builder add(String packageId, String name, String value) {
            if (packageId != null && name != null) {
                map.put(packageId + "." + name, value);
            }
            return this;
        }

        public ServerSettingsSnapshot build() {
            return new ServerSettingsSnapshot(new HashMap<>(map));
        }
    }

    /** The value the server configured, null when it did not. */
    public String get(String packageId, String name) {
        return values.get(packageId + "." + name);
    }

    public int size() {
        return values.size();
    }
}
