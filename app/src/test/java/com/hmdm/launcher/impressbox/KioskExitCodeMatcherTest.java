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
package com.hmdm.launcher.impressbox;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class KioskExitCodeMatcherTest {

    private static final long START = 1_000_000L;

    // Types the digits 500 ms apart; true when the last digit completed the code
    private static boolean type(KioskExitCodeMatcher matcher, String digits, long from, String code) {
        boolean matched = false;
        for (int i = 0; i < digits.length(); i++) {
            matched = matcher.onDigit(digits.charAt(i), from + i * 500L, code);
        }
        return matched;
    }

    @Test
    public void codeTypedInTimeMatches() {
        assertTrue(type(new KioskExitCodeMatcher(), "4826", START, "4826"));
    }

    @Test
    public void matchesOnlyOnTheLastDigit() {
        KioskExitCodeMatcher m = new KioskExitCodeMatcher();
        assertFalse(m.onDigit('4', START, "4826"));
        assertFalse(m.onDigit('8', START + 100, "4826"));
        assertFalse(m.onDigit('2', START + 200, "4826"));
        assertTrue(m.onDigit('6', START + 300, "4826"));
    }

    @Test
    public void digitsBeforeTheCodeDoNotMatter() {
        // e.g. the player's debug screen opened with 0 and its settings with 9 just before
        assertTrue(type(new KioskExitCodeMatcher(), "09094826", START, "4826"));
    }

    @Test
    public void aPauseLongerThanTheGapStartsOver() {
        KioskExitCodeMatcher m = new KioskExitCodeMatcher();
        assertFalse(type(m, "48", START, "4826"));
        long late = START + 500 + KioskExitCodeMatcher.MAX_GAP_MS + 1;
        assertFalse(m.onDigit('2', late, "4826"));
        assertFalse(m.onDigit('6', late + 500, "4826"));
        assertTrue(type(m, "4826", late + 1000, "4826"));
    }

    @Test
    public void exactlyTheGapStillCounts() {
        KioskExitCodeMatcher m = new KioskExitCodeMatcher();
        assertFalse(type(m, "482", START, "4826"));
        assertTrue(m.onDigit('6', START + 1000 + KioskExitCodeMatcher.MAX_GAP_MS, "4826"));
    }

    @Test
    public void afterAMatchTheNextCodeNeedsAllItsDigitsAgain() {
        KioskExitCodeMatcher m = new KioskExitCodeMatcher();
        assertTrue(type(m, "4826", START, "4826"));
        // "26" right after must not complete "48" + "26" from the previous code
        assertFalse(type(m, "26", START + 2500, "4826"));
        assertTrue(type(m, "4826", START + 3500, "4826"));
    }

    @Test
    public void code9999IsFourNinesEachWithinTheGap() {
        KioskExitCodeMatcher m = new KioskExitCodeMatcher();
        assertFalse(type(m, "999", START, "9999"));
        assertTrue(m.onDigit('9', START + 1500, "9999"));
    }

    @Test
    public void ninesFurtherApartThanTheGapNeverMatch9999() {
        KioskExitCodeMatcher m = new KioskExitCodeMatcher();
        for (int i = 0; i < 10; i++) {
            assertFalse(m.onDigit('9', START + i * (KioskExitCodeMatcher.MAX_GAP_MS + 1), "9999"));
        }
    }

    @Test
    public void longInputKeepsMatchingTheEnd() {
        KioskExitCodeMatcher m = new KioskExitCodeMatcher();
        String noise = "1234567012345670123456701234567";
        assertFalse(type(m, noise, START, "4826"));
        assertTrue(type(m, "4826", START + noise.length() * 500L, "4826"));
    }
}
