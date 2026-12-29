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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What a run produced: the sections (with and without text) and the permissions that would have given more. */
public final class DiagOutput {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public final List<DiagSection> sections;
    /** Permission names that were needed for a requested section and are not held, in order of first need. */
    public final List<String> missingPermissions;

    public DiagOutput(List<DiagSection> sections, List<String> missingPermissions) {
        this.sections = sections;
        this.missingPermissions = missingPermissions;
    }

    /** Name to text of the sections that have text, in order (what goes to the chunk builder). */
    public Map<String, String> texts() {
        Map<String, String> m = new LinkedHashMap<>();
        for (DiagSection s : sections) {
            if (s.sent()) {
                m.put(s.name, s.text);
            }
        }
        return m;
    }

    public Set<String> truncated() {
        Set<String> t = new LinkedHashSet<>();
        for (DiagSection s : sections) {
            if (s.sent() && s.truncated) {
                t.add(s.name);
            }
        }
        return t;
    }

    public int sentCount() {
        int n = 0;
        for (DiagSection s : sections) {
            if (s.sent()) {
                n++;
            }
        }
        return n;
    }

    /**
     * The {@code data} of the command result: diagId, per section {code, chunks, bytes} (and reason / truncated when
     * they apply), the missing permissions. {@code counts} is what the chunk builder queued (section to {chunks, bytes});
     * a section with text but no entry there was not queued and is reported FAILED.
     */
    public ObjectNode resultData(String diagId, Map<String, int[]> counts) {
        ObjectNode data = MAPPER.createObjectNode();
        data.put("diagId", diagId);
        ObjectNode secs = data.putObject("sections");
        for (DiagSection s : sections) {
            ObjectNode o = secs.putObject(s.name);
            int[] c = counts == null ? null : counts.get(s.name);
            if (s.sent() && c == null) {
                o.put("code", "FAILED");
                o.put("chunks", 0);
                o.put("bytes", 0);
                o.put("reason", "not queued");
                continue;
            }
            o.put("code", s.code);
            o.put("chunks", s.sent() ? c[0] : 0);
            o.put("bytes", s.sent() ? c[1] : 0);
            if (s.reason != null) {
                o.put("reason", s.reason);
            }
            if (s.truncated) {
                o.put("truncated", true);
            }
        }
        ArrayNode miss = data.putArray("missingPermissions");
        for (String p : missingPermissions) {
            miss.add(p);
        }
        return data;
    }
}
