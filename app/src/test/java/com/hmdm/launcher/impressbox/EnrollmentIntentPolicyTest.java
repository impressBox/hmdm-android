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

import static com.hmdm.launcher.impressbox.EnrollmentIntentPolicy.Decision;
import static com.hmdm.launcher.impressbox.EnrollmentIntentPolicy.decide;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class EnrollmentIntentPolicyTest {

    private static final int OWN = 10123; // the launcher's own uid
    private static final int OTHER_APP = 10456;

    @Test
    public void noExtrasIsNothingToDecide() {
        assertEquals(Decision.NO_EXTRAS, decide(false, true, OTHER_APP));
        assertTrue(decide(false, true, OTHER_APP).apply);
    }

    @Test
    public void notEnrolledTakesExtrasFromAnyone() {
        assertEquals(Decision.ACCEPT_NOT_ENROLLED, decide(true, false, OTHER_APP));
        assertEquals(Decision.ACCEPT_NOT_ENROLLED, decide(true, false, EnrollmentIntentPolicy.UID_UNKNOWN));
        assertEquals(Decision.ACCEPT_NOT_ENROLLED, decide(true, false, EnrollmentIntentPolicy.UID_SHELL));
    }

    @Test
    public void enrolledIgnoresOtherApps() {
        Decision d = decide(true, true, OTHER_APP);
        assertEquals(Decision.REFUSE_ENROLLED, d);
        assertFalse(d.apply);
    }

    @Test
    public void enrolledIgnoresUnknownCaller() {
        assertFalse(decide(true, true, EnrollmentIntentPolicy.UID_UNKNOWN).apply);
    }

    @Test
    public void enrolledStillTakesTheWritersAdbStart() {
        assertEquals(Decision.ACCEPT_TRUSTED_CALLER, decide(true, true, EnrollmentIntentPolicy.UID_SHELL));
        assertEquals(Decision.ACCEPT_TRUSTED_CALLER, decide(true, true, EnrollmentIntentPolicy.UID_ROOT));
    }

    @Test
    public void theLaunchersOwnUidIsNotTrusted() {
        assertEquals(Decision.REFUSE_ENROLLED, decide(true, true, OWN));
        assertFalse(decide(true, true, OWN).apply);
    }

    @Test
    public void systemUidIsNotTrusted() {
        assertFalse(decide(true, true, 1000).apply);
    }

    @Test
    public void enrollmentExtraKeys() {
        for (String k : new String[]{"com.hmdm.BASE_URL", "com.hmdm.DEVICE_ID", "com.hmdm.CONFIG",
                "com.hmdm.GROUP", "com.hmdm.CUSTOMER", "com.hmdm.SERVER_PROJECT", "ru.headwind.kiosk.DEVICE_ID"}) {
            assertTrue(k, EnrollmentIntentPolicy.isEnrollmentExtra(k));
        }
        assertFalse(EnrollmentIntentPolicy.isEnrollmentExtra("com.hmdm.OPEN_WIFI"));
        assertFalse(EnrollmentIntentPolicy.isEnrollmentExtra(null));
    }

    @Test
    public void refusalLineHasNoExtraValues() {
        String line = EnrollmentIntentPolicy.formatRefusal(OTHER_APP, "com.evil");
        assertEquals("enroll_intent refused uid=10456 package=com.evil reason=enrolled", line);
        assertEquals("enroll_intent refused uid=-1 reason=enrolled", EnrollmentIntentPolicy.formatRefusal(-1, null));
    }

    @Test
    public void onlyShellAndRootAreTrustedCallers() {
        assertTrue(EnrollmentIntentPolicy.isTrustedCaller(EnrollmentIntentPolicy.UID_SHELL));
        assertTrue(EnrollmentIntentPolicy.isTrustedCaller(EnrollmentIntentPolicy.UID_ROOT));
        assertFalse(EnrollmentIntentPolicy.isTrustedCaller(OWN));
        assertFalse(EnrollmentIntentPolicy.isTrustedCaller(10124));
        assertFalse(EnrollmentIntentPolicy.isTrustedCaller(EnrollmentIntentPolicy.UID_UNKNOWN));
    }
}
