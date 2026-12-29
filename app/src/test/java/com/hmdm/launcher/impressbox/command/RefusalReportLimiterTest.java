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

package com.hmdm.launcher.impressbox.command;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RefusalReportLimiterTest {

    @Test
    public void tenPerHour() {
        RefusalReportLimiter l = new RefusalReportLimiter();
        for (int i = 0; i < 10; i++) {
            assertTrue(l.allow(1000 + i));
        }
        assertFalse(l.allow(1100));
        assertFalse(l.allow(4599));
        assertTrue("the first report left the window", l.allow(4601));
    }

    @Test
    public void heldBackReportsAreCountedUntilTaken() {
        RefusalReportLimiter l = new RefusalReportLimiter();
        for (int i = 0; i < 10; i++) {
            assertTrue(l.allow(1000 + i));
        }
        assertFalse(l.allow(1100));
        assertFalse(l.allow(1101));
        assertFalse(l.allow(1102));
        assertEquals(3, l.takeSuppressed());
        assertEquals("reset by taking", 0, l.takeSuppressed());
        assertTrue(l.allow(4700));
        assertEquals(0, l.takeSuppressed());
    }
}
