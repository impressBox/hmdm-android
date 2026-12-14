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

import com.fasterxml.jackson.databind.JsonNode;

/**
 * {@code ethernetSet} as a {@link NetworkGuard.Change} (pure; the route does the device work). The restore state is the
 * configuration read through the route before anything is written, so the guard's pending record holds it on disk
 * before {@link #apply}. After the write the route is read back and must show the wanted configuration: a vendor API that
 * answers "Succeeded" without changing anything (OTAP) is caught here and the guard restores.
 */
public final class EthernetChange implements NetworkGuard.Change {

    private final EthernetRoute route;
    private final String iface;
    private final EthernetConfig target;

    public EthernetChange(EthernetRoute route, String iface, EthernetConfig target) {
        this.route = route;
        this.iface = iface;
        this.target = target;
    }

    @Override
    public String kind() {
        return NetState.ETHERNET;
    }

    @Override
    public String capture() throws Exception {
        EthernetConfig current = route.read(iface);
        if (current == null) {
            throw new IllegalStateException("the route returned no configuration");
        }
        return NetState.ethernet(iface, route.id(), current);
    }

    @Override
    public String apply() throws Exception {
        route.write(iface, target);
        EthernetConfig now = route.read(iface);
        if (!target.sameAs(now)) {
            throw new IllegalStateException("read-back does not show the new configuration: " + now);
        }
        return null;
    }

    /**
     * Restore from the state text of the pending record, by the route it names. Idempotent: writes the old configuration
     * and reads it back. Throws when the route is gone or the write did not hold (the guard keeps the record and retries).
     */
    public static void restore(String state, EthernetRoutes routes) throws Exception {
        JsonNode s = NetState.parse(state);
        EthernetConfig old = EthernetConfig.fromJson(s.path("config"));
        String iface = s.path("iface").asText("");
        if (old == null || !EthernetRules.ifaceOk(iface)) {
            throw new IllegalArgumentException("the restore state of ethernetSet is not usable");
        }
        EthernetRoute route = routes.find(s.path("route").asText(null));
        if (route == null) {
            throw new IllegalStateException("route " + s.path("route").asText("?") + " is not present");
        }
        route.write(iface, old);
        EthernetConfig now = route.read(iface);
        if (!old.sameAs(now)) {
            throw new IllegalStateException("after the restore the read-back shows " + now);
        }
    }
}
