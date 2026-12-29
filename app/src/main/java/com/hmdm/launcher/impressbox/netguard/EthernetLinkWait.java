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

import java.util.List;

/**
 * The wait after an Ethernet write (pure): the stored configuration is not proof, because some Android levels apply it
 * only when the link restarts. The change waits, bounded, until the live link properties show the target IPv4 address
 * (static) or any IPv4 address (DHCP lease); otherwise it fails so the guard restores.
 */
public final class EthernetLinkWait {

    public static final long TIMEOUT_MS = 30_000;
    public static final long POLL_MS = 1_000;

    private EthernetLinkWait() {
    }

    /** The IPv4 addresses (dotted text) the Ethernet network of the interface has now; empty when there is none. */
    public interface Probe {
        List<String> ipv4Addresses(String iface);
    }

    public interface Clock {
        long nowMs();

        void sleep(long ms) throws InterruptedException;
    }

    /** True when the addresses satisfy the target: the static address is among them, or (DHCP) there is any address. */
    public static boolean shows(EthernetConfig target, List<String> addresses) {
        if (addresses == null || addresses.isEmpty()) {
            return false;
        }
        if (target.dhcp) {
            return true;
        }
        return addresses.contains(target.address);
    }

    /** Polls until {@link #shows} or the timeout. A probe that throws counts as "not yet". An interrupt ends the wait with false. */
    public static boolean await(Probe probe, Clock clock, EthernetConfig target, String iface, long timeoutMs, long pollMs) {
        long until = clock.nowMs() + timeoutMs;
        while (true) {
            try {
                if (shows(target, probe.ipv4Addresses(iface))) {
                    return true;
                }
            } catch (RuntimeException e) {
                // not there yet
            }
            long left = until - clock.nowMs();
            if (left <= 0) {
                return false;
            }
            try {
                clock.sleep(Math.min(pollMs, left));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }
}
