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

/** One finished log document: the NDJSON line (without the line end), its document time and sequence number. */
public final class BuiltDocument {
    public final String json;
    public final long ts;
    public final long seq;

    public BuiltDocument(String json, long ts, long seq) {
        this.json = json;
        this.ts = ts;
        this.seq = seq;
    }

    @Override
    public String toString() {
        return json;
    }
}
