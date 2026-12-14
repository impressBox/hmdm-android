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

import java.util.ArrayList;
import java.util.List;

/**
 * Runs the sections of one collectDiag against a {@link DiagSource}. A section the device cannot give does not stop
 * the others: the partial answer carries the code of each section and the permissions that are missing. Logcat text is
 * cut to the line count and masked here, then the total is fitted to the cap. Pure.
 */
public final class DiagRunner {

    private DiagRunner() {
    }

    public static DiagOutput run(DiagPlan plan, DiagSource src, long maxTotalBytes) {
        List<DiagSection> sections = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String name : plan.sections) {
            sections.add(one(name, plan, src, missing));
        }
        return new DiagOutput(DiagLimits.fit(sections, maxTotalBytes), missing);
    }

    private static DiagSection one(String name, DiagPlan plan, DiagSource src, List<String> missing) {
        if (DiagPlan.LOGCAT_ALL.equals(name) && !src.holds(DiagSource.READ_LOGS)) {
            need(missing, DiagSource.READ_LOGS);
            return DiagSection.missing(name, "NEEDS_PRIVILEGE", DiagSource.READ_LOGS);
        }
        if (DiagPlan.EXIT_REASONS.equals(name)) {
            if (src.sdk() < DiagSource.EXIT_REASONS_MIN_SDK) {
                return DiagSection.missing(name, "UNSUPPORTED", "needs Android 11 (sdk 30), this is sdk " + src.sdk());
            }
            if (!src.holds(DiagSource.DUMP)) {
                need(missing, DiagSource.DUMP);
                return DiagSection.missing(name, "NEEDS_PRIVILEGE", DiagSource.DUMP);
            }
        }
        try {
            String text;
            switch (name) {
                case DiagPlan.STATUS:
                    text = src.status();
                    break;
                case DiagPlan.PACKAGES:
                    text = src.packages();
                    break;
                case DiagPlan.STORAGE:
                    text = src.storage();
                    break;
                case DiagPlan.NETWORK:
                    text = src.network();
                    break;
                case DiagPlan.PERMISSIONS:
                    text = src.permissions();
                    break;
                case DiagPlan.LOGCAT_OWN:
                    text = LogcatText.mask(LogcatText.tail(src.logcatOwn(plan), plan.logcatLines));
                    break;
                case DiagPlan.LOGCAT_ALL:
                    text = LogcatText.mask(LogcatText.tail(src.logcatAll(plan), plan.logcatLines));
                    break;
                case DiagPlan.EXIT_REASONS:
                    text = LogcatText.mask(src.exitReasons());
                    break;
                default:
                    return DiagSection.missing(name, "UNSUPPORTED", "unknown section");
            }
            return DiagSection.ok(name, text);
        } catch (SecurityException e) {
            // the system refused although the permission check passed (revoked meanwhile, or a ROM rule)
            return DiagSection.missing(name, "NEEDS_PRIVILEGE", "refused by the system: " + short1(e));
        } catch (java.util.concurrent.TimeoutException e) {
            return DiagSection.missing(name, "FAILED", "timed out: " + e.getMessage());
        } catch (Exception e) {
            return DiagSection.missing(name, "FAILED", short1(e));
        }
    }

    private static void need(List<String> missing, String p) {
        if (!missing.contains(p)) {
            missing.add(p);
        }
    }

    private static String short1(Exception e) {
        String m = e.getMessage();
        String s = e.getClass().getSimpleName() + (m == null ? "" : ": " + m);
        return s.length() > 200 ? s.substring(0, 200) : s;
    }
}
