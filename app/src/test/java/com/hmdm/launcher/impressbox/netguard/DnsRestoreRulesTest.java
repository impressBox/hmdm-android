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
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DnsRestoreRulesTest {

    @Test
    public void onlyAHostnameRefusedAsNotServingFallsBack() {
        assertTrue(DnsRestoreRules.fallBackToOpportunistic("hostname", true));
        assertFalse(DnsRestoreRules.fallBackToOpportunistic("hostname", false));
        assertFalse(DnsRestoreRules.fallBackToOpportunistic("opportunistic", true));
        assertFalse(DnsRestoreRules.fallBackToOpportunistic("off", true));
        assertFalse(DnsRestoreRules.fallBackToOpportunistic(null, true));
    }

    @Test
    public void hostRetriesBackOffAndEnd() {
        assertEquals(2 * 60_000L, DnsRestoreRules.hostRetryDelayMs(0));
        assertEquals(10 * 60_000L, DnsRestoreRules.hostRetryDelayMs(1));
        assertEquals(30 * 60_000L, DnsRestoreRules.hostRetryDelayMs(2));
        assertEquals(60 * 60_000L, DnsRestoreRules.hostRetryDelayMs(3));
        assertEquals(60 * 60_000L, DnsRestoreRules.hostRetryDelayMs(DnsRestoreRules.MAX_HOST_RETRIES - 1));
        assertEquals(-1, DnsRestoreRules.hostRetryDelayMs(DnsRestoreRules.MAX_HOST_RETRIES));
        assertEquals(-1, DnsRestoreRules.hostRetryDelayMs(-1));
    }

    @Test
    public void aRetryRunsOnlyWhileTheModeIsStillOpportunistic() {
        assertTrue(DnsRestoreRules.retryStillWanted("opportunistic"));
        assertFalse(DnsRestoreRules.retryStillWanted("hostname"));
        assertFalse(DnsRestoreRules.retryStillWanted("off"));
        assertFalse(DnsRestoreRules.retryStillWanted(""));
    }
}
