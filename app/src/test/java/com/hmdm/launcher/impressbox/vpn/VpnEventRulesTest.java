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
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class VpnEventRulesTest {

    private static final long T0 = 1_800_000_000_000L;

    private static VpnEventRules.Observation up(long now, long handshakeMs) {
        VpnEventRules.Observation o = new VpnEventRules.Observation();
        o.nowMs = now;
        o.wanted = true;
        o.configured = true;
        o.address = "10.66.1.5";
        o.statusPresent = true;
        o.statusTimeMs = now;
        o.tunnelState = "UP";
        o.handshakeMs = handshakeMs;
        o.alwaysOnHeld = true;
        return o;
    }

    private static VpnEventRules.Observation down(long now) {
        VpnEventRules.Observation o = up(now, 0);
        o.tunnelState = "DOWN";
        return o;
    }

    private static String types(List<VpnEventRules.Event> l) {
        StringBuilder sb = new StringBuilder();
        for (VpnEventRules.Event e : l) {
            sb.append(e.type.substring("launcher.vpn.".length())).append(e.payload.containsKey("state")
                    ? ":" + e.payload.get("state") : "").append(' ');
        }
        return sb.toString().trim();
    }

    @Test
    public void firstUpAfterBootHasNoDowntimeAndTriggerBoot() {
        VpnEventRules r = new VpnEventRules();
        assertEquals("", types(r.observe(down(T0))));
        List<VpnEventRules.Event> l = r.observe(up(T0 + 60_000, T0 + 59_000));
        assertEquals("up handshake:fresh", types(l));
        assertEquals("boot", l.get(0).payload.get("trigger"));
        assertFalse(l.get(0).payload.containsKey("downForSec"));
        assertEquals("10.66.1.5", l.get(0).payload.get("address"));
        assertEquals(true, l.get(0).payload.get("alwaysOn"));
        assertEquals("VPN up: 10.66.1.5, always-on", l.get(0).message);
    }

    @Test
    public void upAfterDownCarriesDowntimeAndTrigger() {
        VpnEventRules r = new VpnEventRules();
        r.observe(up(T0, T0));
        r.observe(down(T0 + 60_000));
        r.observe(down(T0 + 120_000));
        VpnEventRules.Observation o = up(T0 + 180_000, T0 + 179_000);
        o.trigger = "config";
        List<VpnEventRules.Event> l = r.observe(o);
        assertEquals("config", l.get(0).payload.get("trigger"));
        assertEquals(120L, l.get(0).payload.get("downForSec"));
    }

    @Test
    public void downReasons() {
        VpnEventRules r = new VpnEventRules();
        r.observe(up(T0, T0));
        VpnEventRules.Observation e = down(T0 + 60_000);
        e.error = "boom";
        List<VpnEventRules.Event> l = r.observe(e);
        assertEquals("down", types(l));
        assertEquals("error", l.get(0).payload.get("reason"));
        assertEquals("boom", l.get(0).payload.get("detail"));
        assertEquals(60L, l.get(0).payload.get("upForSec"));
        assertEquals("warn", l.get(0).severity);

        VpnEventRules r2 = new VpnEventRules();
        r2.observe(up(T0, T0));
        VpnEventRules.Observation off = up(T0 + 60_000, T0);
        off.wanted = false;
        off.configured = false;
        assertEquals("config", r2.observe(off).get(0).payload.get("reason"));

        VpnEventRules r3 = new VpnEventRules();
        r3.observe(up(T0, T0));
        VpnEventRules.Observation old = up(T0 + 10 * 60_000, T0);
        old.statusTimeMs = T0 + 2 * 60_000;
        assertEquals("processDied", r3.observe(old).get(0).payload.get("reason"));

        VpnEventRules r4 = new VpnEventRules();
        r4.observe(up(T0, T0));
        assertEquals("unknown", r4.observe(down(T0 + 60_000)).get(0).payload.get("reason"));
    }

    @Test
    public void nothingWhileStateIsUnchanged() {
        VpnEventRules r = new VpnEventRules();
        r.observe(up(T0, T0));
        for (int i = 1; i < 20; i++) {
            assertEquals("", types(r.observe(up(T0 + i * 60_000L, T0 + i * 60_000L - 30_000))));
        }
        VpnEventRules d = new VpnEventRules();
        for (int i = 0; i < 20; i++) {
            assertEquals("", types(d.observe(down(T0 + i * 60_000L))));
        }
    }

    @Test
    public void handshakeStaleThenFreshAgain() {
        VpnEventRules r = new VpnEventRules();
        r.observe(up(T0, T0));
        List<VpnEventRules.Event> stale = r.observe(up(T0 + 400_000, T0 + 100_000));
        assertEquals("handshake:stale", types(stale));
        assertEquals(300L, stale.get(0).payload.get("handshakeAgeSec"));
        assertEquals("fresh", stale.get(0).payload.get("previousState"));
        assertEquals("warn", stale.get(0).severity);
        assertEquals("", types(r.observe(up(T0 + 460_000, T0 + 100_000))));
        List<VpnEventRules.Event> fresh = r.observe(up(T0 + 520_000, T0 + 500_000));
        assertEquals("handshake:fresh", types(fresh));
        assertEquals("stale", fresh.get(0).payload.get("previousState"));
        assertEquals("info", fresh.get(0).severity);
    }

    @Test
    public void ageIsMeasuredAtStatusTimeNotNow() {
        VpnEventRules r = new VpnEventRules();
        VpnEventRules.Observation o = up(T0 + 100_000, T0);
        o.statusTimeMs = T0 + 100_000;
        r.observe(o);
        // status written 100 s after a handshake, read 80 s later: still fresh (100 s), not 180 s
        VpnEventRules.Observation later = up(T0 + 190_000, T0);
        later.statusTimeMs = T0 + 100_000;
        assertEquals("", types(r.observe(later)));
        assertEquals(100L, VpnEventRules.handshakeAgeSec(later));
    }

    @Test
    public void exactlyThreeMinutesIsStillFresh() {
        VpnEventRules r = new VpnEventRules();
        assertEquals("up handshake:fresh", types(r.observe(up(T0 + 180_000, T0))));
        assertEquals("handshake:stale", types(r.observe(up(T0 + 181_000, T0))));
    }

    @Test
    public void neverAfterThreeMinutesWithoutHandshake() {
        VpnEventRules r = new VpnEventRules();
        assertEquals("up", types(r.observe(up(T0, 0))));
        assertEquals("", types(r.observe(up(T0 + 120_000, 0))));
        List<VpnEventRules.Event> never = r.observe(up(T0 + 181_000, 0));
        assertEquals("handshake:never", types(never));
        assertFalse(never.get(0).payload.containsKey("handshakeAgeSec"));
        assertFalse(never.get(0).payload.containsKey("previousState"));
        assertEquals("", types(r.observe(up(T0 + 241_000, 0))));
        assertEquals("handshake:fresh", types(r.observe(up(T0 + 300_000, T0 + 299_000))));
    }

    @Test
    public void flappingTunnelIsCappedAndCounted() {
        VpnEventRules r = new VpnEventRules();
        int sent = 0;
        long t = T0;
        r.observe(down(t));
        for (int i = 0; i < 20; i++) {
            t += 20_000;
            sent += r.observe(i % 2 == 0 ? up(t, t) : down(t)).size();
        }
        // 20 transitions in under 7 minutes: only FLAP_MAX events (handshake events count too)
        assertEquals(VpnEventRules.FLAP_MAX, sent);
        // 10 minutes later the budget is back and the next event reports what was dropped
        t += VpnEventRules.FLAP_WINDOW_MS + 1000;
        List<VpnEventRules.Event> l = r.observe(up(t, t));
        assertFalse(l.isEmpty());
        assertTrue(((Integer) l.get(0).payload.get("suppressed")) > 0);
        // and the counter is reset
        t += 30_000;
        List<VpnEventRules.Event> l2 = r.observe(down(t));
        assertFalse(l2.get(0).payload.containsKey("suppressed"));
    }

    @Test
    public void enrollmentSuccessOnlyWhenNewOrAfterFailure() {
        VpnEventRules r = new VpnEventRules();
        List<VpnEventRules.Event> a = r.enrollment(T0, true, "10.66.1.5", "PUB=", 200, null);
        assertEquals(1, a.size());
        assertEquals("launcher.vpn.enrolled", a.get(0).type);
        assertEquals("VPN enrolled: address 10.66.1.5", a.get(0).message);
        assertEquals(true, a.get(0).payload.get("ok"));
        assertEquals("PUB=", a.get(0).payload.get("publicKey"));
        assertEquals(1, a.get(0).payload.get("attempt"));
        assertEquals(0, r.enrollment(T0 + 1000, true, "10.66.1.5", "PUB=", 200, null).size());
        assertEquals(1, r.enrollment(T0 + 2000, true, "10.66.1.9", "PUB=", 200, null).size());
        assertEquals(1, r.enrollment(T0 + 3000, false, null, "PUB=", 503, "HTTP 503").size());
        assertEquals(1, r.enrollment(T0 + 4000, true, "10.66.1.9", "PUB=", 200, null).size());
    }

    @Test
    public void enrollmentFailureRepeatsAreDeduped() {
        VpnEventRules r = new VpnEventRules();
        List<VpnEventRules.Event> f = r.enrollment(T0, false, null, "PUB=", 0, "timeout");
        assertEquals(1, f.size());
        assertEquals("warn", f.get(0).severity);
        assertEquals("timeout", f.get(0).payload.get("reason"));
        assertFalse(f.get(0).payload.containsKey("address"));
        assertFalse(f.get(0).payload.containsKey("httpStatus"));
        assertEquals(0, r.enrollment(T0 + 60_000, false, null, "PUB=", 0, "timeout").size());
        assertEquals(1, r.enrollment(T0 + 120_000, false, null, "PUB=", 403, "HTTP 403 bad sig").size());
        assertEquals(0, r.enrollment(T0 + 180_000, false, null, "PUB=", 403, "HTTP 403 bad sig").size());
        // the same failure again an hour later is sent once more
        assertEquals(1, r.enrollment(T0 + 120_000 + VpnEventRules.ENROLL_FAIL_REPEAT_MS, false, null, "PUB=", 403,
                "HTTP 403 bad sig").size());
    }

    @Test
    public void enrollmentReasonIsCutAtThreeHundred() {
        VpnEventRules r = new VpnEventRules();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            sb.append('x');
        }
        List<VpnEventRules.Event> f = r.enrollment(T0, false, null, "PUB=", 0, sb.toString());
        assertEquals(300, ((String) f.get(0).payload.get("reason")).length());
    }

    @Test
    public void alwaysOnSetClearedAndFailed() {
        VpnEventRules r = new VpnEventRules();
        List<VpnEventRules.Event> set = r.alwaysOnAsked(T0, true, true, null);
        assertEquals("Always-on VPN set", set.get(0).message);
        assertEquals(false, set.get(0).payload.get("lockdown"));
        assertEquals("info", set.get(0).severity);
        List<VpnEventRules.Event> failed = r.alwaysOnAsked(T0 + 1, true, false, "not device owner");
        assertEquals("warn", failed.get(0).severity);
        assertEquals(false, failed.get(0).payload.get("ok"));
        assertEquals("not device owner", failed.get(0).payload.get("reason"));
        assertEquals(0, r.alwaysOnAsked(T0 + 2, true, false, "not device owner").size());
        assertEquals("Always-on VPN cleared", r.alwaysOnAsked(T0 + 3, false, true, null).get(0).message);
    }

    @Test
    public void alwaysOnLostWhenSystemDropsIt() {
        VpnEventRules r = new VpnEventRules();
        r.alwaysOnAsked(T0, true, true, null);
        r.observe(up(T0 + 1000, T0));
        VpnEventRules.Observation gone = up(T0 + 61_000, T0 + 60_000);
        gone.alwaysOnHeld = false;
        List<VpnEventRules.Event> l = r.observe(gone);
        assertEquals("launcher.vpn.alwaysOn", l.get(0).type);
        assertEquals("lost", l.get(0).payload.get("reason"));
        assertEquals(false, l.get(0).payload.get("ok"));
        // only once
        gone.nowMs += 60_000;
        gone.statusTimeMs = gone.nowMs;
        gone.handshakeMs = gone.nowMs;
        assertEquals("", types(r.observe(gone)));
    }

    @Test
    public void alwaysOnHeldFromBeforeStartCanBeLostToo() {
        VpnEventRules r = new VpnEventRules();
        r.observe(up(T0, T0));
        VpnEventRules.Observation gone = up(T0 + 60_000, T0 + 59_000);
        gone.alwaysOnHeld = false;
        assertEquals("lost", r.observe(gone).get(0).payload.get("reason"));
    }

    @Test
    public void deliberateClearIsNotLost() {
        VpnEventRules r = new VpnEventRules();
        r.observe(up(T0, T0));
        r.alwaysOnAsked(T0 + 1000, false, true, null);
        VpnEventRules.Observation off = up(T0 + 60_000, T0 + 59_000);
        off.alwaysOnHeld = false;
        off.wanted = false;
        for (VpnEventRules.Event e : r.observe(off)) {
            assertFalse(e.type.equals("launcher.vpn.alwaysOn"));
        }
    }

    @Test
    public void nothingEverContainsKeysOrSecrets() {
        VpnEventRules r = new VpnEventRules();
        VpnEventRules.Observation o = up(T0, 0);
        o.error = "failed";
        for (VpnEventRules.Event e : r.observe(o)) {
            assertNull(e.payload.get("privateKey"));
        }
    }
}
