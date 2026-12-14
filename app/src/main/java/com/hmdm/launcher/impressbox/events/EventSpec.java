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
package com.hmdm.launcher.impressbox.events;

import java.util.LinkedHashMap;
import java.util.Map;

/** One structured event before it becomes a document: type, severity, one-line message and the payload keys. */
public final class EventSpec {
    public final String type;
    public final String severity;
    public final String message;
    public final Map<String, Object> payload;

    public EventSpec(String type, String severity, String message, Map<String, Object> payload) {
        this.type = type;
        this.severity = severity;
        this.message = message;
        this.payload = payload;
    }

    /** Small helper for the builders: puts the value unless it is null (the contract never uses null). */
    static void put(Map<String, Object> m, String key, Object value) {
        if (value != null) {
            m.put(key, value);
        }
    }

    static Map<String, Object> map() {
        return new LinkedHashMap<>();
    }
}
