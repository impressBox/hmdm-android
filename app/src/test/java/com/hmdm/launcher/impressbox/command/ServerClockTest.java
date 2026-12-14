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

public class ServerClockTest {

    @Test
    public void parsesKnownInstants() {
        assertEquals(1_609_459_200L, ServerClock.parseHttpDate("Fri, 01 Jan 2021 00:00:00 GMT"));
        assertEquals(1_609_459_200L, ServerClock.parseHttpDate("  Fri, 01 Jan 2021 00:00:00 GMT "));
    }

    @Test
    public void rejectsWhatIsNotAnHttpDateOrNotPlausible() {
        assertEquals(-1, ServerClock.parseHttpDate(null));
        assertEquals(-1, ServerClock.parseHttpDate(""));
        assertEquals(-1, ServerClock.parseHttpDate("yesterday"));
        assertEquals(-1, ServerClock.parseHttpDate("2026-12-15T08:12:31Z"));
        assertEquals(-1, ServerClock.parseHttpDate("Thu, 01 Jan 1970 00:00:00 GMT"));
        assertEquals(-1, ServerClock.parseHttpDate("Mon, 01 Jan 2101 00:00:00 GMT"));
    }

    @Test
    public void usesTheDeviceClockUntilTheServerAnswers() {
        long[] mono = {5000};
        ServerClock c = new ServerClock(() -> mono[0], () -> 1_900_000_000_000L);
        assertFalse(c.hasServerTime());
        assertEquals(1_900_000_000L, c.nowSeconds());
    }

    @Test
    public void carriesTheServerTimeForwardWithTheMonotonicClock() {
        long[] mono = {5000};
        long[] device = {1_000_000_000_000L}; // a wrong device clock, years back
        ServerClock c = new ServerClock(() -> mono[0], () -> device[0]);
        c.observeDateHeader("Fri, 01 Jan 2021 00:00:00 GMT");
        assertTrue(c.hasServerTime());
        assertEquals(1_609_459_200L, c.nowSeconds());
        mono[0] += 90_000;
        device[0] += 5; // the device clock is not looked at any more
        assertEquals(1_609_459_290L, c.nowSeconds());
    }

    @Test
    public void aBadHeaderChangesNothing() {
        long[] mono = {0};
        ServerClock c = new ServerClock(() -> mono[0], () -> 1_900_000_000_000L);
        c.observeDateHeader("Fri, 01 Jan 2021 00:00:00 GMT");
        c.observeDateHeader("garbage");
        c.observeDateHeader(null);
        assertEquals(1_609_459_200L, c.nowSeconds());
    }

    @Test
    public void theLatestAnswerWins() {
        long[] mono = {0};
        ServerClock c = new ServerClock(() -> mono[0], () -> 0);
        c.observeDateHeader("Fri, 01 Jan 2021 00:00:00 GMT");
        mono[0] = 10_000;
        c.observeDateHeader("Fri, 01 Jan 2021 01:00:00 GMT");
        assertEquals(1_609_462_800L, c.nowSeconds());
    }
}
