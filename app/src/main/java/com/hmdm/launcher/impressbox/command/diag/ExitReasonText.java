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

import java.util.List;

/** Text of the exitReasons section: ApplicationExitInfo of the player (Android 11+). Pure. */
public final class ExitReasonText {

    /** Cap of the trace kept for one ANR or native crash. */
    public static final int TRACE_CAP_BYTES = 32 * 1024;
    /** Cap of all traces of one section. */
    public static final int TRACES_TOTAL_CAP_BYTES = 96 * 1024;

    public static final int REASON_CRASH_NATIVE = 5;
    public static final int REASON_ANR = 6;

    private ExitReasonText() {
    }

    /** Whether the trace of this reason is worth reading (ANR and native crash only). */
    public static boolean wantsTrace(int reason) {
        return reason == REASON_ANR || reason == REASON_CRASH_NATIVE;
    }

    public static String reasonName(int reason) {
        switch (reason) {
            case 0: return "UNKNOWN";
            case 1: return "EXIT_SELF";
            case 2: return "SIGNALED";
            case 3: return "LOW_MEMORY";
            case 4: return "CRASH";
            case 5: return "CRASH_NATIVE";
            case 6: return "ANR";
            case 7: return "INITIALIZATION_FAILURE";
            case 8: return "PERMISSION_CHANGE";
            case 9: return "EXCESSIVE_RESOURCE_USAGE";
            case 10: return "USER_REQUESTED";
            case 11: return "USER_STOPPED";
            case 12: return "DEPENDENCY_DIED";
            case 13: return "OTHER";
            case 14: return "FREEZER";
            case 15: return "PACKAGE_STATE_CHANGE";
            case 16: return "PACKAGE_UPDATED";
            default: return "REASON_" + reason;
        }
    }

    public static String importanceName(int importance) {
        switch (importance) {
            case 100: return "FOREGROUND";
            case 125: return "FOREGROUND_SERVICE";
            case 150: return "TOP_SLEEPING";
            case 200: return "VISIBLE";
            case 230: return "PERCEPTIBLE";
            case 300: return "SERVICE";
            case 325: return "TOP_SLEEPING";
            case 350: return "CANT_SAVE_STATE";
            case 400: return "CACHED";
            case 1000: return "GONE";
            default: return "IMPORTANCE_" + importance;
        }
    }

    /** Newest first, as the system gives them. Traces share the section's total trace cap. */
    public static String build(String pkg, List<ExitRecord> records) {
        StringBuilder sb = new StringBuilder();
        sb.append("package: ").append(pkg).append('\n');
        sb.append("records: ").append(records.size()).append('\n');
        int traceBudget = TRACES_TOTAL_CAP_BYTES;
        int i = 0;
        for (ExitRecord r : records) {
            sb.append('\n').append('#').append(i++).append(' ').append(DiagText.time(r.timestampMs)).append(' ')
                    .append(reasonName(r.reason)).append('\n');
            sb.append("  status: ").append(r.status).append('\n');
            sb.append("  importance: ").append(importanceName(r.importance)).append(" (").append(r.importance)
                    .append(")\n");
            sb.append("  pss: ").append(r.pssKb).append(" kB, rss: ").append(r.rssKb).append(" kB\n");
            sb.append("  pid: ").append(r.pid).append(", process: ").append(DiagText.orUnknown(r.processName))
                    .append('\n');
            sb.append("  timestamp: ").append(r.timestampMs).append('\n');
            sb.append("  description: ").append(DiagText.orUnknown(r.description).replace('\n', ' ')).append('\n');
            if (r.trace != null && !r.trace.isEmpty()) {
                String t = r.trace;
                if (traceBudget <= 0) {
                    sb.append("  trace: left out, the section's trace cap is used up\n");
                    continue;
                }
                t = DiagLimits.cutBytes(t, Math.min(traceBudget, TRACE_CAP_BYTES));
                traceBudget -= t.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                sb.append("  trace:\n");
                for (String line : t.split("\n", -1)) {
                    if (!line.isEmpty()) {
                        sb.append("    ").append(line).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }
}
