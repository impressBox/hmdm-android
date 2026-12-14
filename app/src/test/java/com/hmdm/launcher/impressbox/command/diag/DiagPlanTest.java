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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

import java.util.Arrays;

public class DiagPlanTest {

    private static final ObjectMapper M = new ObjectMapper();

    @Test
    public void noArgumentsMeansEverythingWithTheDefaults() throws Exception {
        for (DiagPlan p : new DiagPlan[]{DiagPlan.fromArgs(null), DiagPlan.fromArgs(M.readTree("{}")),
                DiagPlan.fromArgs(M.readTree("{\"sections\":[]}"))}) {
            assertEquals(DiagPlan.ALL, p.sections);
            assertEquals(1000, p.logcatLines);
            assertEquals(0, p.sinceMinutes);
        }
    }

    @Test
    public void namedSectionsKeepTheFixedOrderAndDropUnknownNames() throws Exception {
        DiagPlan p = DiagPlan.fromArgs(M.readTree(
                "{\"sections\":[\"logcatAll\",\"status\",\"bogus\",\"status\"],\"logcatLines\":50,\"sinceMinutes\":99999}"));
        assertEquals(Arrays.asList("status", "logcatAll"), p.sections);
        assertEquals(100, p.logcatLines);
        assertEquals(1440, p.sinceMinutes);
        assertTrue(p.wants("status"));
        assertTrue(!p.wants("network"));
    }

    @Test
    public void lineCountIsClampedBothWays() throws Exception {
        assertEquals(5000, DiagPlan.fromArgs(M.readTree("{\"logcatLines\":900000}")).logcatLines);
        assertEquals(250, DiagPlan.fromArgs(M.readTree("{\"logcatLines\":250}")).logcatLines);
    }
}
