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

package com.hmdm.launcher.impressbox.firstaid;

import java.util.Locale;

/** {@code first_aid_mode}: off (default, also for anything unreadable), observe (events only), act (runs the command). */
public enum FirstAidMode {
    OFF("off"), OBSERVE("observe"), ACT("act");

    public final String wire;

    FirstAidMode(String wire) {
        this.wire = wire;
    }

    /** Anything that is not exactly observe or act is off: a typo must never switch the reflexes on. */
    public static FirstAidMode parse(String value) {
        if (value != null) {
            String s = value.trim().toLowerCase(Locale.ROOT);
            if (s.equals("observe")) {
                return OBSERVE;
            }
            if (s.equals("act")) {
                return ACT;
            }
        }
        return OFF;
    }
}
