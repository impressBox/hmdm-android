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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class EthernetClassesTest {

    @After
    public void restore() {
        EthernetClasses.overrideForTests(null);
    }

    @Test
    public void theRealTableIsEmptyUntilALabClassIsProven() {
        assertTrue(EthernetClasses.table().isEmpty());
        for (String[] d : new String[][] {{"Sony", "BRAVIA 4K VH22"}, {"HIKVISION", "t982_ar301"}, {"rockchip", "rk356x_box"},
                {"Allwinner", "t507"}, {"Philips", "BDL4550D"}, {"samsung", "SM-T500"}}) {
            for (int sdk = 26; sdk <= 36; sdk++) {
                assertFalse(d[0] + " " + sdk, EthernetClasses.offered(d[0], d[1], sdk));
                assertNull(EthernetClasses.find(d[0], d[1], sdk));
            }
        }
    }

    @Test
    public void anEntryMatchesManufacturerModelAndSdkWithoutCase() {
        List<EthernetClasses.Entry> t = Arrays.asList(
                new EthernetClasses.Entry("Sony", "BRAVIA 4K VH22", 29, 29, EthernetShellRoute.ID),
                new EthernetClasses.Entry("Hikvision", null, 30, 0, "hikvision-otap"));
        assertEquals(EthernetShellRoute.ID, EthernetClasses.find(t, "sony", "bravia 4k vh22", 29).routeId);
        assertNull(EthernetClasses.find(t, "Sony", "BRAVIA 4K VH22", 30));
        assertNull(EthernetClasses.find(t, "Sony", "BRAVIA 4K VH22", 28));
        assertNull(EthernetClasses.find(t, "Sony", "other", 29));
        assertEquals("hikvision-otap", EthernetClasses.find(t, "HIKVISION", "anything", 33).routeId);
        assertNull(EthernetClasses.find(t, "Hikvision", "x", 29));
        assertNull(EthernetClasses.find(t, null, "x", 33));
        assertNull(EthernetClasses.find(Collections.<EthernetClasses.Entry>emptyList(), "Sony", "x", 29));
    }

    @Test
    public void theTestOverrideDrivesOffered() {
        EthernetClasses.overrideForTests(Arrays.asList(new EthernetClasses.Entry("Lab", "Box", 26, 0, EthernetShellRoute.ID)));
        assertTrue(EthernetClasses.offered("Lab", "Box", 30));
        assertFalse(EthernetClasses.offered("Lab", "Other", 30));
        assertNotNull(EthernetClasses.find("lab", "box", 26));
        EthernetClasses.overrideForTests(null);
        assertFalse(EthernetClasses.offered("Lab", "Box", 30));
    }

    @Test
    public void ethernetSetIsNeverOfferedByLevelAlone() {
        assertFalse(NetCommandRules.offered(NetState.ETHERNET, 34, true));
        assertFalse(NetCommandRules.offeredCommands(34, true).contains(NetState.ETHERNET));
    }
}
