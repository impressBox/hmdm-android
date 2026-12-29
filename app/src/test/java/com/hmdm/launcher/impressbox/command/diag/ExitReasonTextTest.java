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

public class ExitReasonTextTest {

    private static ExitRecord rec(int reason, String trace) {
        ExitRecord r = new ExitRecord();
        r.reason = reason;
        r.status = 9;
        r.importance = 400;
        r.pssKb = 100;
        r.rssKb = 200;
        r.pid = 4321;
        r.processName = "com.impressplayer";
        r.description = "crash\nsecond line";
        r.trace = trace;
        return r;
    }

    @Test
    public void everyFieldIsInTheText() {
        List<ExitRecord> l = new ArrayList<>();
        l.add(rec(6, "main\n  at x\n"));
        String s = ExitReasonText.build("com.impressplayer", l);
        assertTrue(s, s.contains("package: com.impressplayer"));
        assertTrue(s, s.contains("records: 1"));
        assertTrue(s, s.contains("ANR"));
        assertTrue(s, s.contains("status: 9"));
        assertTrue(s, s.contains("importance: CACHED (400)"));
        assertTrue(s, s.contains("pss: 100 kB, rss: 200 kB"));
        assertTrue(s, s.contains("pid: 4321, process: com.impressplayer"));
        assertTrue(s, s.contains("description: crash second line"));
        assertTrue(s, s.contains("  trace:\n    main\n      at x\n"));
    }

    @Test
    public void aRecordWithoutTraceHasNoTraceLine() {
        List<ExitRecord> l = new ArrayList<>();
        l.add(rec(10, null));
        assertFalse(ExitReasonText.build("p", l).contains("trace"));
    }

    @Test
    public void onlyAnrAndNativeCrashWantATrace() {
        assertTrue(ExitReasonText.wantsTrace(6));
        assertTrue(ExitReasonText.wantsTrace(5));
        assertFalse(ExitReasonText.wantsTrace(4));
        assertFalse(ExitReasonText.wantsTrace(3));
    }

    @Test
    public void tracesAreCappedEachAndInTotal() {
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 40_000; i++) {
            big.append('x');
        }
        List<ExitRecord> l = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            l.add(rec(6, big.toString()));
        }
        String s = ExitReasonText.build("p", l);
        assertEquals(3, countOf(s, "  trace:\n"));
        assertEquals(1, countOf(s, "left out"));
        assertTrue(s.length() < 3 * 32_768 + 4_000);
    }

    @Test
    public void unknownNumbersGetANumberedName() {
        assertEquals("REASON_99", ExitReasonText.reasonName(99));
        assertEquals("IMPORTANCE_7", ExitReasonText.importanceName(7));
        assertEquals("LOW_MEMORY", ExitReasonText.reasonName(3));
    }

    private static int countOf(String s, String what) {
        int n = 0;
        int i = 0;
        while ((i = s.indexOf(what, i)) >= 0) {
            n++;
            i += what.length();
        }
        return n;
    }
}
