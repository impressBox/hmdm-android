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

package com.hmdm.launcher.impressbox.vpn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VpnEnrollmentRulesTest {

    private static final long T0 = 1_800_000_000_000L;
    private static final long MIN = 60_000L;
    private static final String KEY = "PUBKEYPUBKEYPUBKEYPUBKEYPUBKEYPUBKEYPUBKEY1=";
    private static final String PRIVATE = "PRIVKEYPRIVKEYPRIVKEYPRIVKEYPRIVKEYPRIVKEY2=";

    private static VpnEnrollmentRules.Cached cached(String id, String key, long timeMs) {
        VpnEnrollmentRules.Cached c = new VpnEnrollmentRules.Cached();
        c.deviceId = id;
        c.publicKey = key;
        c.address = "10.66.1.5";
        c.timeMs = timeMs;
        return c;
    }

    // ---- rename keeps the tunnel -------------------------------------------------------------------------------

    @Test
    public void renameKeepsCachedRegistrationAndEnrolsInBackground() {
        VpnEnrollmentRules.Decision d = VpnEnrollmentRules.decide(T0, "NEW-7", KEY, cached("OLD-7", KEY, T0 - MIN),
                false, 0, null);
        assertEquals(VpnEnrollmentRules.Kind.RENAMED, d.kind);
        assertTrue("the tunnel keeps running from the cache", d.useCached);
        assertTrue("and the new number is enrolled now", d.attempt);
    }

    @Test
    public void renameRefusedStillKeepsTheTunnelAndBacksOff() {
        VpnEnrollmentRules.Cached c = cached("OLD-7", KEY, T0 - MIN);
        VpnEnrollmentRules.Refusals r = VpnEnrollmentRules.afterFailure(null, "NEW-7", KEY, 409, T0);
        VpnEnrollmentRules.Decision d = VpnEnrollmentRules.decide(T0 + 5 * MIN, "NEW-7", KEY, c, false, T0, r);
        assertTrue(d.useCached);
        assertFalse(d.attempt);
        d = VpnEnrollmentRules.decide(T0 + 31 * MIN, "NEW-7", KEY, c, false, T0, r);
        assertTrue(d.useCached);
        assertTrue(d.attempt);
    }

    @Test
    public void sameNumberSameKeyIsExactAndNotDueBeforeReconfirm() {
        VpnEnrollmentRules.Decision d = VpnEnrollmentRules.decide(T0, "A-1", KEY, cached("A-1", KEY, T0 - MIN),
                false, 0, null);
        assertEquals(VpnEnrollmentRules.Kind.EXACT, d.kind);
        assertTrue(d.useCached);
        assertFalse(d.attempt);
        d = VpnEnrollmentRules.decide(T0 + VpnEnrollmentRules.RECONFIRM_MS + MIN, "A-1", KEY,
                cached("A-1", KEY, T0 - MIN), false, 0, null);
        assertTrue(d.attempt);
        d = VpnEnrollmentRules.decide(T0, "A-1", KEY, cached("A-1", KEY, T0 - MIN), true, 0, null);
        assertTrue("hub lost asks again", d.attempt);
    }

    @Test
    public void keyChangeDropsTheCacheBecauseItBelongsToAnotherKey() {
        VpnEnrollmentRules.Decision d = VpnEnrollmentRules.decide(T0, "A-1", KEY,
                cached("A-1", "OTHEROTHEROTHEROTHEROTHEROTHEROTHEROTHER3=", T0 - MIN), false, 0, null);
        assertEquals(VpnEnrollmentRules.Kind.NONE, d.kind);
        assertFalse(d.useCached);
        assertTrue(d.attempt);
    }

    @Test
    public void emptyDeviceNumberKeepsTheTunnelAndDoesNotAsk() {
        VpnEnrollmentRules.Decision d = VpnEnrollmentRules.decide(T0, "", KEY, cached("A-1", KEY, T0), false, 0, null);
        assertTrue(d.useCached);
        assertFalse(d.attempt);
        d = VpnEnrollmentRules.decide(T0, null, KEY, null, false, 0, null);
        assertFalse(d.useCached);
        assertFalse(d.attempt);
    }

    @Test
    public void notEnrolledRetriesEveryMinuteWithoutRefusals() {
        assertFalse(VpnEnrollmentRules.decide(T0 + 30_000, "A-1", KEY, null, false, T0, null).attempt);
        assertTrue(VpnEnrollmentRules.decide(T0 + MIN + 1, "A-1", KEY, null, false, T0, null).attempt);
    }

    @Test
    public void cachedTunnelKeepsTheThirtyMinuteMinimum() {
        VpnEnrollmentRules.Cached c = cached("OLD", KEY, T0);
        assertFalse(VpnEnrollmentRules.decide(T0 + 29 * MIN, "NEW", KEY, c, false, T0, null).attempt);
        assertTrue(VpnEnrollmentRules.decide(T0 + 31 * MIN, "NEW", KEY, c, false, T0, null).attempt);
    }

    // ---- 403 / 409 back-off ------------------------------------------------------------------------------------

    @Test
    public void refusalScheduleDoublesAndCapsAtTwelveHours() {
        assertEquals(30 * MIN, VpnEnrollmentRules.refusalWaitMs(1));
        assertEquals(60 * MIN, VpnEnrollmentRules.refusalWaitMs(2));
        assertEquals(120 * MIN, VpnEnrollmentRules.refusalWaitMs(3));
        assertEquals(240 * MIN, VpnEnrollmentRules.refusalWaitMs(4));
        assertEquals(480 * MIN, VpnEnrollmentRules.refusalWaitMs(5));
        assertEquals(720 * MIN, VpnEnrollmentRules.refusalWaitMs(6));
        assertEquals(720 * MIN, VpnEnrollmentRules.refusalWaitMs(50));
        assertEquals(30 * MIN, VpnEnrollmentRules.refusalWaitMs(0));
    }

    @Test
    public void notEnrolledAndRefusedWaitsThirtyMinutesNotOne() {
        VpnEnrollmentRules.Refusals r = VpnEnrollmentRules.afterFailure(null, "A-1", KEY, 403, T0);
        assertFalse(VpnEnrollmentRules.decide(T0 + 2 * MIN, "A-1", KEY, null, false, T0, r).attempt);
        assertFalse(VpnEnrollmentRules.decide(T0 + 29 * MIN, "A-1", KEY, null, false, T0, r).attempt);
        assertTrue(VpnEnrollmentRules.decide(T0 + 30 * MIN, "A-1", KEY, null, false, T0, r).attempt);
    }

    @Test
    public void consecutiveRefusalsGrowTheWaitAndSurviveARestart() {
        VpnEnrollmentRules.Refusals r = VpnEnrollmentRules.afterFailure(null, "A-1", KEY, 409, T0);
        r = VpnEnrollmentRules.afterFailure(r, "A-1", KEY, 409, T0 + 30 * MIN);
        assertEquals(2, r.count);
        // lastAttempt 0 = a fresh process; only the stored refusal holds the request back
        assertFalse(VpnEnrollmentRules.decide(T0 + 89 * MIN, "A-1", KEY, null, false, 0, r).attempt);
        assertTrue(VpnEnrollmentRules.decide(T0 + 90 * MIN, "A-1", KEY, null, false, 0, r).attempt);
    }

    @Test
    public void noTightLoopOverADay() {
        VpnEnrollmentRules.Refusals r = null;
        long last = 0;
        int attempts = 0;
        for (long t = T0; t < T0 + 24 * 60 * MIN; t += 5 * MIN) { // the keeper looks every 5 minutes
            VpnEnrollmentRules.Decision d = VpnEnrollmentRules.decide(t, "A-1", KEY, null, false, last, r);
            if (d.attempt) {
                attempts++;
                last = t;
                r = VpnEnrollmentRules.afterFailure(r, "A-1", KEY, 403, t);
            }
        }
        // 0:00, 0:30, 1:30, 3:30, 7:30, 15:30 (and 12 h steps after): never more than 7
        assertTrue("attempts in a day: " + attempts, attempts <= 7);
    }

    @Test
    public void otherFailuresDoNotCountAsRefusals() {
        assertNull(VpnEnrollmentRules.afterFailure(null, "A-1", KEY, 503, T0));
        assertNull(VpnEnrollmentRules.afterFailure(null, "A-1", KEY, 0, T0));
        VpnEnrollmentRules.Refusals r = VpnEnrollmentRules.afterFailure(null, "A-1", KEY, 403, T0);
        assertSame(r, VpnEnrollmentRules.afterFailure(r, "A-1", KEY, 503, T0 + MIN));
        assertTrue(VpnEnrollmentRules.isRefusal(403));
        assertTrue(VpnEnrollmentRules.isRefusal(409));
        assertFalse(VpnEnrollmentRules.isRefusal(401));
        assertFalse(VpnEnrollmentRules.isRefusal(429));
    }

    @Test
    public void newNumberOrNewKeyIsANewRequest() {
        VpnEnrollmentRules.Refusals r = VpnEnrollmentRules.afterFailure(null, "A-1", KEY, 403, T0);
        // another number: normal pace, not held back by the old refusal
        assertTrue(VpnEnrollmentRules.decide(T0 + 2 * MIN, "A-2", KEY, null, false, T0, r).attempt);
        // and its own count starts at 1
        assertEquals(1, VpnEnrollmentRules.afterFailure(r, "A-2", KEY, 403, T0 + 2 * MIN).count);
        assertEquals(1, VpnEnrollmentRules.afterFailure(r, "A-1", "OTHERKEY=", 403, T0 + 2 * MIN).count);
    }

    @Test
    public void clockGoingBackwardsDoesNotBlockForEver() {
        VpnEnrollmentRules.Refusals r = VpnEnrollmentRules.afterFailure(null, "A-1", KEY, 403, T0 + 10 * 60 * MIN);
        assertTrue(VpnEnrollmentRules.decide(T0, "A-1", KEY, null, false, T0 + 10 * 60 * MIN, r).attempt);
    }

    // ---- public key file ---------------------------------------------------------------------------------------

    @Test
    public void publicKeyFileHoldsOnlyThePublicKey() {
        String content = VpnEnrollmentRules.publicKeyFileContent(KEY, PRIVATE);
        assertEquals(KEY + "\n", content);
        assertFalse(content.contains(PRIVATE));
    }

    @Test
    public void privateKeyIsNeverWrittenAsPublicKey() {
        assertNull(VpnEnrollmentRules.publicKeyFileContent(PRIVATE, PRIVATE));
        assertNull(VpnEnrollmentRules.publicKeyFileContent("  " + PRIVATE + "\n", PRIVATE));
        assertNull(VpnEnrollmentRules.publicKeyFileContent("", PRIVATE));
        assertNull(VpnEnrollmentRules.publicKeyFileContent(null, PRIVATE));
    }

    @Test
    public void publicKeyFileIsRewrittenWhenTheKeyChanges() {
        String first = VpnEnrollmentRules.publicKeyFileContent(KEY, PRIVATE);
        assertTrue(VpnEnrollmentRules.publicKeyFileNeedsWrite(first, null));
        assertFalse(VpnEnrollmentRules.publicKeyFileNeedsWrite(first, KEY));
        assertFalse(VpnEnrollmentRules.publicKeyFileNeedsWrite(first, KEY + "\n"));
        String second = VpnEnrollmentRules.publicKeyFileContent("NEWKEYNEWKEYNEWKEYNEWKEYNEWKEYNEWKEYNEWKEY4=", PRIVATE);
        assertTrue(VpnEnrollmentRules.publicKeyFileNeedsWrite(second, first));
        assertFalse(VpnEnrollmentRules.publicKeyFileNeedsWrite(null, first));
    }
}
