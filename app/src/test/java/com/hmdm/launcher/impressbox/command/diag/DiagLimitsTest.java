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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class DiagLimitsTest {

    private static List<DiagSection> list(DiagSection... s) {
        List<DiagSection> l = new ArrayList<>();
        for (DiagSection x : s) {
            l.add(x);
        }
        return l;
    }

    @Test
    public void underTheCapNothingChanges() {
        List<DiagSection> in = list(DiagSection.ok("status", "abc\n"), DiagSection.ok("logcatOwn", "x\ny\n"));
        List<DiagSection> out = DiagLimits.fit(in, 100);
        assertEquals("abc\n", out.get(0).text);
        assertEquals("x\ny\n", out.get(1).text);
        assertFalse(out.get(1).truncated);
    }

    @Test
    public void overTheCapTheOldestLogLinesGoFirstAndOtherSectionsStay() {
        List<DiagSection> out = DiagLimits.fit(list(DiagSection.ok("status", "s\n"),
                DiagSection.ok("logcatAll", "l1\nl2\nl3\nl4\n")), 8);
        assertEquals("s\n", out.get(0).text);
        assertFalse(out.get(0).truncated);
        assertEquals("l3\nl4\n", out.get(1).text);
        assertTrue(out.get(1).truncated);
        assertEquals(8, DiagLimits.total(out));
    }

    @Test
    public void logcatAllIsCutBeforeLogcatOwn() {
        List<DiagSection> out = DiagLimits.fit(list(DiagSection.ok("logcatOwn", "o1\no2\n"),
                DiagSection.ok("logcatAll", "a1\na2\n")), 9);
        assertEquals("o1\no2\n", out.get(0).text);
        assertEquals("a2\n", out.get(1).text);
    }

    @Test
    public void whenLogsAreNotEnoughTheOtherSectionsLoseTheirTail() {
        List<DiagSection> out = DiagLimits.fit(list(DiagSection.ok("logcatOwn", "ab\n"),
                DiagSection.ok("status", "0123456789\n")), 5);
        assertEquals("", out.get(0).text);
        assertEquals("01234", out.get(1).text);
        assertTrue(out.get(1).truncated);
        assertEquals(5, DiagLimits.total(out));
    }

    @Test
    public void sectionsWithoutTextAreKept() {
        List<DiagSection> out = DiagLimits.fit(list(DiagSection.missing("logcatAll", "NEEDS_PRIVILEGE", "READ_LOGS"),
                DiagSection.ok("status", "0123456789")), 4);
        assertFalse(out.get(0).sent());
        assertEquals("NEEDS_PRIVILEGE", out.get(0).code);
        assertEquals("0123", out.get(1).text);
    }

    @Test
    public void aCutNeverSplitsACharacter() {
        assertEquals("aé", DiagLimits.cutBytes("aé€", 3));
        assertEquals("aé€", DiagLimits.cutBytes("aé€", 6));
        assertEquals("", DiagLimits.cutBytes("€", 2));
    }

    @Test
    public void theContractCapIsTwoMebibytes() {
        assertEquals(2 * 1024 * 1024, DiagLimits.MAX_TOTAL_BYTES);
    }
}
