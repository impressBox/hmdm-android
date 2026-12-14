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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class EthernetLinkWaitTest {

    private static final EthernetConfig STATIC = EthernetConfig.staticIp("192.168.1.20", 24, "192.168.1.1",
            Arrays.asList("1.1.1.1"));

    private static final class FakeClock implements EthernetLinkWait.Clock {
        long now;
        long slept;

        @Override
        public long nowMs() {
            return now;
        }

        @Override
        public void sleep(long ms) {
            now += ms;
            slept += ms;
        }
    }

    @Test
    public void staticNeedsTheTargetAddressDhcpAnyAddress() {
        assertFalse(EthernetLinkWait.shows(STATIC, Collections.<String>emptyList()));
        assertFalse(EthernetLinkWait.shows(STATIC, null));
        assertFalse(EthernetLinkWait.shows(STATIC, Arrays.asList("10.0.0.50")));
        assertTrue(EthernetLinkWait.shows(STATIC, Arrays.asList("10.0.0.50", "192.168.1.20")));
        assertFalse(EthernetLinkWait.shows(EthernetConfig.dhcp(), Collections.<String>emptyList()));
        assertTrue(EthernetLinkWait.shows(EthernetConfig.dhcp(), Arrays.asList("10.0.0.7")));
    }

    @Test
    public void returnsAtOnceWhenTheLinkShowsTheTarget() {
        FakeClock clock = new FakeClock();
        assertTrue(EthernetLinkWait.await(i -> Arrays.asList("192.168.1.20"), clock, STATIC, "eth0", 30_000, 1_000));
        assertEquals(0, clock.slept);
    }

    @Test
    public void waitsUntilTheNewAddressAppears() {
        FakeClock clock = new FakeClock();
        EthernetLinkWait.Probe probe = i -> clock.now >= 7_000 ? Arrays.asList("192.168.1.20") : Arrays.asList("10.0.0.50");
        assertTrue(EthernetLinkWait.await(probe, clock, STATIC, "eth0", 30_000, 1_000));
        assertEquals(7_000, clock.slept);
    }

    @Test
    public void givesUpAtTheTimeoutWithTheOldAddressStillThere() {
        FakeClock clock = new FakeClock();
        List<String> calls = new ArrayList<>();
        EthernetLinkWait.Probe probe = i -> {
            calls.add(i);
            return Arrays.asList("10.0.0.50");
        };
        assertFalse(EthernetLinkWait.await(probe, clock, STATIC, "eth0", 30_000, 1_000));
        assertEquals(30_000, clock.slept);
        assertEquals("eth0", calls.get(0));
    }

    @Test
    public void aProbeThatThrowsCountsAsNotYet() {
        FakeClock clock = new FakeClock();
        EthernetLinkWait.Probe probe = i -> {
            if (clock.now < 3_000) {
                throw new IllegalStateException("no connectivity service");
            }
            return Arrays.asList("10.1.1.1");
        };
        assertTrue(EthernetLinkWait.await(probe, clock, EthernetConfig.dhcp(), "eth0", 30_000, 1_000));
        assertEquals(3_000, clock.slept);
    }

    @Test
    public void theLastSleepNeverPassesTheDeadline() {
        FakeClock clock = new FakeClock();
        assertFalse(EthernetLinkWait.await(i -> Collections.<String>emptyList(), clock, STATIC, "eth0", 2_500, 1_000));
        assertEquals(2_500, clock.slept);
    }

    @Test
    public void anInterruptEndsTheWait() {
        EthernetLinkWait.Clock clock = new EthernetLinkWait.Clock() {
            @Override
            public long nowMs() {
                return 0;
            }

            @Override
            public void sleep(long ms) throws InterruptedException {
                throw new InterruptedException();
            }
        };
        assertFalse(EthernetLinkWait.await(i -> Collections.<String>emptyList(), clock, STATIC, "eth0", 30_000, 1_000));
        assertTrue(Thread.interrupted());
    }
}
