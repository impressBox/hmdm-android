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
package com.hmdm.launcher.impressbox.adb.fence;

import java.util.LinkedHashMap;
import java.util.Map;

/** The {@code adb.fence} object of the heartbeat and the payload of the {@code launcher.adb.fence} event. */
public final class FenceReport {

    public static final String EVENT_TYPE = "launcher.adb.fence";

    private FenceReport() {
    }

    /** Fields in contract order; optional ones are left out when they have no value. {@code canaries} may be null. */
    public static Map<String, Object> toMap(FenceMachine m, FenceSettings s, Canaries canaries) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("state", m.state().wire);
        o.put("mode", s.mode.name().toLowerCase(java.util.Locale.ROOT));
        o.put("route", s.route.wire);
        if (canaries != null) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("v4in", canaries.v4in.wire());
            c.put("v4out", canaries.v4out.wire());
            c.put("v6in", canaries.v6in.wire());
            o.put("canaries", c);
        }
        if (m.reason() != null) {
            o.put("reason", m.reason());
        }
        if (m.failure() != null) {
            o.put("failure", m.failure());
        }
        if (m.appliedAfterMs() >= 0) {
            o.put("appliedAfterMs", m.appliedAfterMs());
        }
        o.put("reapplies", m.reapplies());
        o.put("hardFailureBoots", m.hardFailureBoots());
        return o;
    }
}
