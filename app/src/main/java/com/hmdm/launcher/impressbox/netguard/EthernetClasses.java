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

package com.hmdm.launcher.impressbox.netguard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Per-class allow-list of {@code ethernetSet} (pure). A device class is offered the command only when a route to write
 * AND restore its Ethernet configuration is proven on a lab box of that class (docs/ethernet-static-ip.md, T10). The
 * table is EMPTY in P4.3d1: nothing is proven yet, so the command is offered on no device. P4.3d2 adds the proven classes.
 *
 * <p>An entry names the manufacturer and, optionally, the model (both compared without case, as Build.MANUFACTURER and
 * Build.MODEL), the SDK range, and the id of the route ({@link EthernetShellRoute#ID} or a vendor adapter).</p>
 */
public final class EthernetClasses {

    /** One proven class. {@code model} null = every model of the manufacturer; {@code maxSdk} 0 = no upper bound. */
    public static final class Entry {
        public final String manufacturer;
        public final String model;
        public final int minSdk;
        public final int maxSdk;
        public final String routeId;

        public Entry(String manufacturer, String model, int minSdk, int maxSdk, String routeId) {
            this.manufacturer = manufacturer;
            this.model = model;
            this.minSdk = minSdk;
            this.maxSdk = maxSdk;
            this.routeId = routeId;
        }

        boolean matches(String manuf, String mod, int sdk) {
            return same(manufacturer, manuf) && (model == null || same(model, mod)) && sdk >= minSdk
                    && (maxSdk == 0 || sdk <= maxSdk);
        }
    }

    /** The proven classes. Empty until P4.3d2 (device lab). */
    private static final List<Entry> PROVEN = Collections.emptyList();

    private static volatile List<Entry> override;

    private EthernetClasses() {
    }

    /** The table in force: the proven classes, or the test override. */
    public static List<Entry> table() {
        List<Entry> o = override;
        return o != null ? o : PROVEN;
    }

    /** Tests only: replaces the table; null puts the real one back. */
    static void overrideForTests(List<Entry> entries) {
        override = entries == null ? null : Collections.unmodifiableList(new ArrayList<>(entries));
    }

    /** The first entry that fits this device, null when the class is not proven. */
    public static Entry find(List<Entry> table, String manufacturer, String model, int sdk) {
        for (Entry e : table) {
            if (e.matches(manufacturer, model, sdk)) {
                return e;
            }
        }
        return null;
    }

    public static Entry find(String manufacturer, String model, int sdk) {
        return find(table(), manufacturer, model, sdk);
    }

    /** True when {@code ethernetSet} is offered on this device: its class is proven (so the handler is registered). */
    public static boolean offered(String manufacturer, String model, int sdk) {
        return find(manufacturer, model, sdk) != null;
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && a.trim().toLowerCase(Locale.ROOT).equals(b.trim().toLowerCase(Locale.ROOT));
    }
}
