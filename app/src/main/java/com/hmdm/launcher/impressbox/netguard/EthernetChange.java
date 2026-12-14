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
    private final EthernetLinkWait.Probe link;
    private final EthernetLinkWait.Clock clock;

    public EthernetChange(EthernetRoute route, String iface, EthernetConfig target) {
        this(route, iface, target, null, null);
    }

    /** With a live link probe: after the read-back the change waits until the link shows the target (see {@link EthernetLinkWait}). */
    public EthernetChange(EthernetRoute route, String iface, EthernetConfig target, EthernetLinkWait.Probe link,
                          EthernetLinkWait.Clock clock) {
        this.route = route;
        this.iface = iface;
        this.target = target;
        this.link = link;
        this.clock = clock;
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
        if (EthernetRules.syntaxProblem(current) != null) {
            // a state the restore could not write back (an IPv6 gateway or DNS, too many servers): do not start
            return null;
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
        if (link != null && !EthernetLinkWait.await(link, clock, target, iface, EthernetLinkWait.TIMEOUT_MS,
                EthernetLinkWait.POLL_MS)) {
            // the stored configuration is not what the link runs (Android 8/9 may apply it only at the next link restart)
            throw new IllegalStateException("the Ethernet link does not show the new configuration after "
                    + EthernetLinkWait.TIMEOUT_MS / 1000 + " s");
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
