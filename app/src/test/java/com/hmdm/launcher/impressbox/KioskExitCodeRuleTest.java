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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class KioskExitCodeRuleTest {

    @Test
    public void emptyOrOffMeansNoCode() {
        assertNull(KioskExitCodeRule.normalize(null));
        assertNull(KioskExitCodeRule.normalize(""));
        assertNull(KioskExitCodeRule.normalize("   "));
        assertNull(KioskExitCodeRule.normalize("off"));
        assertNull(KioskExitCodeRule.normalize(" OFF "));
        assertEquals("4826", KioskExitCodeRule.normalize(" 4826 "));
    }

    // 9999 stays the impressbox code (decision 2026-12-14); repeated digits and the player's keys 0 / 9 are allowed
    @Test
    public void default9999IsAccepted() {
        assertNull(KioskExitCodeRule.problem("9999"));
    }

    @Test
    public void repeatedDigitsAndPlayerKeysAreAccepted() {
        for (String code : new String[]{"0000", "1111", "0909", "77777777"}) {
            assertNull(code, KioskExitCodeRule.problem(code));
        }
    }

    @Test
    public void tooShortOrTooLongIsRefused() {
        assertNotNull(KioskExitCodeRule.problem("123"));
        assertNotNull(KioskExitCodeRule.problem("9"));
        assertNotNull(KioskExitCodeRule.problem("12345678901234567"));
        assertNull(KioskExitCodeRule.problem("1234567890123456"));
    }

    @Test
    public void notOnlyDigitsIsRefused() {
        for (String code : new String[]{"12a4", "12 34", "-1234", "1234#", "\"1234"}) {
            assertNotNull(code, KioskExitCodeRule.problem(code));
        }
    }

    @Test
    public void ordinaryPinsAreAccepted() {
        for (String code : new String[]{"4826", "1990", "9091", "2580", "13579"}) {
            assertNull(code, KioskExitCodeRule.problem(code));
        }
    }

    @Test
    public void problemNeverRepeatsTheCode() {
        // The reason goes to the server log; the code itself must not
        for (String code : new String[]{"123", "12345678901234567", "12a4", "99 99"}) {
            String problem = KioskExitCodeRule.problem(code);
            assertNotNull(code, problem);
            assertEquals(code + ": " + problem, -1, problem.indexOf(code));
        }
    }
}
