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

import java.nio.charset.StandardCharsets;

/** One section of the output: its text, or the reason why there is none. Immutable. */
public final class DiagSection {
    public final String name;
    /** A code name of docs/launcher-remote-commands.json: OK, NEEDS_PRIVILEGE, UNSUPPORTED or FAILED. */
    public final String code;
    /** Null when {@code code} is not OK. */
    public final String text;
    /** Why there is no text (a permission name, a short sentence); null for OK. */
    public final String reason;
    /** True when the text was cut to fit the total. */
    public final boolean truncated;

    private DiagSection(String name, String code, String text, String reason, boolean truncated) {
        this.name = name;
        this.code = code;
        this.text = text;
        this.reason = reason;
        this.truncated = truncated;
    }

    public static DiagSection ok(String name, String text) {
        return new DiagSection(name, "OK", text == null ? "" : text, null, false);
    }

    public static DiagSection missing(String name, String code, String reason) {
        return new DiagSection(name, code, null, reason, false);
    }

    public DiagSection cut(String newText) {
        return new DiagSection(name, code, newText, reason, true);
    }

    public boolean sent() {
        return text != null;
    }

    public long bytes() {
        return text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
    }
}
