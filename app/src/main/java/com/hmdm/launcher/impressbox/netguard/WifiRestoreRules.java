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

import java.util.ArrayList;
import java.util.List;

/**
 * What a {@code wifiAdd} restore has to do, decided from the saved state and the list of configured networks the
 * launcher can see. Pure. The list is "unknown" when it is null, or empty where an empty list cannot be trusted (location
 * off, Wi-Fi off, not loaded yet): then nothing may be concluded from it and the restore either removes the network by
 * its saved id and checks the answer, or fails so the record stays and the restore is tried again.
 */
public final class WifiRestoreRules {

    /** One configured network as the launcher sees it. */
    public static final class Net {
        public final int id;
        public final String ssid;

        public Net(int id, String ssid) {
            this.id = id;
            this.ssid = ssid;
        }
    }

    public static final class Plan {
        /** Network ids to remove; every removal must report success. */
        public final List<Integer> remove;
        /** True when the list could not be used: removal by saved id only, and a refusal there is an error. */
        public final boolean listUnknown;
        /** The network to switch back to, -1 for none. */
        public final int enable;
        /** Null when the plan can be carried out, else why not (the restore must throw). */
        public final String problem;

        Plan(List<Integer> remove, boolean listUnknown, int enable, String problem) {
            this.remove = remove;
            this.listUnknown = listUnknown;
            this.enable = enable;
            this.problem = problem;
        }
    }

    private WifiRestoreRules() {
    }

    /**
     * @param state        the guard's restore state ({@link NetState#wifi})
     * @param configured   the configured networks, null when the call failed
     * @param emptyTrusted whether an empty list means "no networks" ({@link NetCommandRules#emptyWifiListTrusted})
     */
    public static Plan plan(String state, List<Net> configured, boolean emptyTrusted) {
        JsonNode s = NetState.parse(state);
        String ssid = s.path("ssid").asText("");
        int prev = s.path("prevNetId").asInt(-1);
        int added = s.path("addedId").asInt(-1);
        List<Integer> remove = new ArrayList<>();
        boolean unknown = configured == null || (configured.isEmpty() && !emptyTrusted);
        if (unknown) {
            if (added < 0) {
                return new Plan(remove, true, prev,
                        "the list of configured networks is not available and the added network id is not known");
            }
            remove.add(added);
            return new Plan(remove, true, prev, null);
        }
        // wifiAdd refuses an SSID that already exists (with a list it can read), so a configuration with this SSID
        // other than the previous network is ours; the saved id is removed as well when it is still there
        for (Net n : configured) {
            if (n.id != prev && (n.id == added || NetState.sameSsid(n.ssid, ssid))) {
                remove.add(n.id);
            }
        }
        // the saved id is always removed: a list that is empty or not up to date must not leave the added network behind
        if (added >= 0 && added != prev && !remove.contains(added)) {
            remove.add(added);
        }
        return new Plan(remove, false, prev, null);
    }

    /**
     * Whether a {@code removeNetwork(id)} that answered false may be accepted. Only when the list read now is non-empty
     * and does not hold the id (the network is gone already); an unknown, empty or unreadable list proves nothing.
     *
     * @param listUnknown the plan was made without a usable list
     * @param listNow     the configured networks read after the refusal, null when the call failed
     */
    public static boolean removalRefusalAcceptable(boolean listUnknown, int id, List<Net> listNow) {
        if (listUnknown || listNow == null || listNow.isEmpty()) {
            return false;
        }
        for (Net n : listNow) {
            if (n.id == id) {
                return false;
            }
        }
        return true;
    }
}
