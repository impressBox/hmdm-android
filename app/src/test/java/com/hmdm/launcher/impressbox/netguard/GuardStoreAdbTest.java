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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;

public class GuardStoreAdbTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static GuardRecord record(String kind, String previous) {
        return new GuardRecord("c1", kind, GuardRecord.VERIFYING, previous, 45, 1000, 2000, 3000, 7, 10, 20, 0);
    }

    private static final EthernetConfig OLD = EthernetConfig.staticIp("10.0.0.50", 24, "10.0.0.1", Arrays.asList("10.0.0.2"));

    @Test
    public void onlyAnEthernetRecordOfTheShellRouteNeedsAdb() {
        assertTrue(GuardStore.needsAdb(record(NetState.ETHERNET, NetState.ethernet("eth0", EthernetShellRoute.ID, OLD))));
        assertFalse(GuardStore.needsAdb(record(NetState.ETHERNET, NetState.ethernet("eth0", "hikvision-otap", OLD))));
        assertFalse(GuardStore.needsAdb(record(NetState.WIFI, NetState.wifi("x", 1, "y", 2))));
        assertFalse(GuardStore.needsAdb(record(NetState.ETHERNET, "garbage")));
        assertFalse(GuardStore.needsAdb(null));
    }

    @Test
    public void theQueryFollowsTheFileAndEndsWhenTheRecordIsGone() {
        File f = new File(tmp.getRoot(), "pending.json");
        GuardStore store = new GuardStore(f);
        assertFalse(store.needsAdb());
        assertTrue(store.write(record(NetState.ETHERNET, NetState.ethernet("eth0", EthernetShellRoute.ID, OLD))));
        assertTrue(store.needsAdb());
        store.clear();
        assertFalse(store.needsAdb());
    }
}
