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

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The arguments of collectDiag, with the defaults of docs/launcher-remote-commands.json. Pure. */
public final class DiagPlan {

    public static final String STATUS = "status";
    public static final String PACKAGES = "packages";
    public static final String STORAGE = "storage";
    public static final String NETWORK = "network";
    public static final String PERMISSIONS = "permissions";
    public static final String LOGCAT_OWN = "logcatOwn";
    public static final String LOGCAT_ALL = "logcatAll";
    public static final String EXIT_REASONS = "exitReasons";

    /** All sections, in the order they are sent. */
    public static final List<String> ALL = Collections.unmodifiableList(Arrays.asList(
            STATUS, PACKAGES, STORAGE, NETWORK, PERMISSIONS, LOGCAT_OWN, LOGCAT_ALL, EXIT_REASONS));

    public static final int DEFAULT_LOGCAT_LINES = 1000;
    public static final int MIN_LOGCAT_LINES = 100;
    public static final int MAX_LOGCAT_LINES = 5000;
    public static final int MAX_SINCE_MINUTES = 1440;

    public final List<String> sections;
    public final int logcatLines;
    /** 0 = no time limit. */
    public final int sinceMinutes;

    public DiagPlan(List<String> sections, int logcatLines, int sinceMinutes) {
        this.sections = Collections.unmodifiableList(new ArrayList<>(sections));
        this.logcatLines = Math.max(MIN_LOGCAT_LINES, Math.min(MAX_LOGCAT_LINES, logcatLines));
        this.sinceMinutes = Math.max(0, Math.min(MAX_SINCE_MINUTES, sinceMinutes));
    }

    /**
     * Reads the validated arguments. A missing or empty {@code sections} means all of them (the sections the device
     * cannot give are then reported with their reason, not hidden). Unknown names and repeats are dropped; the order
     * is always the order of {@link #ALL}.
     */
    public static DiagPlan fromArgs(JsonNode args) {
        List<String> chosen = new ArrayList<>();
        JsonNode s = args == null ? null : args.get("sections");
        if (s != null && s.isArray() && s.size() > 0) {
            for (String name : ALL) {
                for (JsonNode n : s) {
                    if (name.equals(n.asText())) {
                        chosen.add(name);
                        break;
                    }
                }
            }
        }
        if (chosen.isEmpty()) {
            chosen.addAll(ALL);
        }
        int lines = args == null ? DEFAULT_LOGCAT_LINES : args.path("logcatLines").asInt(DEFAULT_LOGCAT_LINES);
        int since = args == null ? 0 : args.path("sinceMinutes").asInt(0);
        return new DiagPlan(chosen, lines, since);
    }

    public boolean wants(String section) {
        return sections.contains(section);
    }
}
