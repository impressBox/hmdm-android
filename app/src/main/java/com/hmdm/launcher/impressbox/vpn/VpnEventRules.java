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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure rules that turn what the keeper sees (docs/launcher-events.json, launcher.vpn.*) into events, with
 * dedup so a flapping tunnel or a registrar that is down does not flood the queue. No Android classes, no clock
 * of its own: every call gets the time. Used from one thread (the VpnKeeper handler thread).
 *
 * Rules:
 * - up / down: sent on a change of the effective tunnel state. At most FLAP_MAX of them per FLAP_WINDOW_MS; the
 *   rest are dropped and counted, and the next event that passes carries "suppressed" (the state in
 *   launcher.status is always the true one).
 * - handshake: sent on a change of state only (fresh / stale / never), same budget. Age is measured at the time
 *   the tunnel process wrote its status, so a status that is a minute old cannot make a fresh handshake look stale.
 * - enrolment: success only when the address is new or the previous result was a failure; failure when the reason
 *   is new or the same one was last sent ENROLL_FAIL_REPEAT_MS ago.
 * - always-on: sent when it was set, cleared, lost (we wanted it and the system no longer holds it) or the
 *   attempt failed; the same failure reason only once.
 */
public final class VpnEventRules {

    public static final long HANDSHAKE_STALE_MS = 180_000L;
    public static final long NEVER_AFTER_MS = 180_000L;
    // A status older than this while the tunnel process should refresh it every minute: the process is gone
    public static final long STATUS_STALE_MS = 4 * 60_000L;
    public static final long FLAP_WINDOW_MS = 10 * 60_000L;
    public static final int FLAP_MAX = 6;
    public static final long ENROLL_FAIL_REPEAT_MS = 60 * 60_000L;
    public static final int MAX_TEXT = 300;

    public static final String SEV_INFO = "info";
    public static final String SEV_WARN = "warn";

    /** One event to queue. */
    public static final class Event {
        public final String type;
        public final String severity;
        public final String message;
        public final Map<String, Object> payload;

        Event(String type, String severity, String message, Map<String, Object> payload) {
            this.type = type;
            this.severity = severity;
            this.message = message;
            this.payload = payload;
        }
    }

    /** What the keeper saw at one moment. */
    public static final class Observation {
        public long nowMs;
        /** The VPN is wanted (setting / build). */
        public boolean wanted;
        /** wg.conf exists. */
        public boolean configured;
        public String address;
        public boolean statusPresent;
        public long statusTimeMs;
        /** "UP", "DOWN", ... as the tunnel process wrote it. */
        public String tunnelState;
        public String error;
        /** Epoch ms of the last handshake, 0 = none. */
        public long handshakeMs;
        public long rxBytes;
        public long txBytes;
        /** The launcher is the system's always-on VPN right now. */
        public boolean alwaysOnHeld;
        /** boot | config | keeper | command: why this observation was made (used for the up event). */
        public String trigger = "keeper";
    }

    private static final String ST_FRESH = "fresh";
    private static final String ST_STALE = "stale";
    private static final String ST_NEVER = "never";

    // tunnel
    private Boolean up;
    private boolean everUp;
    private long upSinceMs;
    private long downSinceMs;
    private String handshakeState;
    private final Budget tunnelBudget = new Budget();
    private final Budget alwaysOnBudget = new Budget();
    // enrolment
    private int attempts;
    private Boolean lastEnrollOk;
    private String lastEnrollAddress;
    private String lastEnrollReason;
    private long lastEnrollFailEventMs;
    // always-on
    private Boolean heldBefore;
    private boolean wantedHold;
    private String lastAlwaysOnFailure;

    /** True when the status describes a tunnel that is up right now. */
    public static boolean effectiveUp(Observation o) {
        return o.wanted && o.configured && o.statusPresent && "UP".equals(o.tunnelState)
                && o.error == null && o.nowMs - o.statusTimeMs <= STATUS_STALE_MS;
    }

    /** Handshake age in seconds at the time the status was written; -1 when there never was a handshake. */
    public static long handshakeAgeSec(Observation o) {
        if (o.handshakeMs <= 0) {
            return -1;
        }
        long ref = o.statusPresent ? o.statusTimeMs : o.nowMs;
        return Math.max(0, (ref - o.handshakeMs) / 1000);
    }

    public List<Event> observe(Observation o) {
        List<Event> out = new ArrayList<>();
        boolean nowUp = effectiveUp(o);
        if (up == null) {
            // first look since the process started
            up = nowUp;
            if (nowUp) {
                everUp = true;
                upSinceMs = o.nowMs;
                tunnelEvent(out, o, upEvent(o, null, "boot"));
                handshakeState = null;
            }
        } else if (nowUp && !up) {
            // the first up since boot has no downForSec and trigger boot
            Long downFor = everUp && downSinceMs > 0 ? Long.valueOf((o.nowMs - downSinceMs) / 1000) : null;
            String trigger = everUp ? o.trigger : "boot";
            everUp = true;
            up = true;
            upSinceMs = o.nowMs;
            handshakeState = null;
            tunnelEvent(out, o, upEvent(o, downFor, trigger));
        } else if (!nowUp && up) {
            up = false;
            downSinceMs = o.nowMs;
            handshakeState = null;
            tunnelEvent(out, o, downEvent(o));
        } else if (!nowUp && downSinceMs == 0) {
            downSinceMs = o.nowMs;
        }
        if (nowUp) {
            handshake(out, o);
        }
        alwaysOnObserved(out, o);
        return out;
    }

    private Event upEvent(Observation o, Long downForSec, String trigger) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("address", o.address == null ? "" : o.address);
        p.put("alwaysOn", o.alwaysOnHeld);
        p.put("trigger", trigger);
        if (downForSec != null) {
            p.put("downForSec", downForSec);
        }
        return new Event("launcher.vpn.up", SEV_INFO,
                "VPN up: " + (o.address == null ? "?" : o.address) + (o.alwaysOnHeld ? ", always-on" : ""), p);
    }

    private Event downEvent(Observation o) {
        String reason;
        String detail = null;
        if (o.error != null) {
            reason = "error";
            detail = cut(o.error);
        } else if (!o.wanted || !o.configured) {
            reason = "config";
        } else if (!o.statusPresent || o.nowMs - o.statusTimeMs > STATUS_STALE_MS) {
            reason = "processDied";
        } else {
            reason = "unknown";
        }
        long upFor = upSinceMs > 0 ? Math.max(0, (o.nowMs - upSinceMs) / 1000) : 0;
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("reason", reason);
        if (detail != null) {
            p.put("detail", detail);
        }
        p.put("upForSec", upFor);
        return new Event("launcher.vpn.down", SEV_WARN, "VPN down: " + reason + ", was up " + upFor + " s", p);
    }

    private void handshake(List<Event> out, Observation o) {
        long age = handshakeAgeSec(o);
        String state;
        if (age < 0) {
            state = o.nowMs - upSinceMs >= NEVER_AFTER_MS ? ST_NEVER : null;
        } else {
            state = age * 1000 > HANDSHAKE_STALE_MS ? ST_STALE : ST_FRESH;
        }
        if (state == null || state.equals(handshakeState)) {
            return;
        }
        String previous = handshakeState;
        handshakeState = state;
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("state", state);
        if (age >= 0) {
            p.put("handshakeAgeSec", age);
        }
        if (previous != null) {
            p.put("previousState", previous);
        }
        p.put("rxBytes", o.rxBytes);
        p.put("txBytes", o.txBytes);
        String message = ST_NEVER.equals(state) ? "VPN handshake never: none " + NEVER_AFTER_MS / 1000 + " s after up"
                : "VPN handshake " + state + ": last one " + age + " s ago";
        tunnelEvent(out, o, new Event("launcher.vpn.handshake", ST_FRESH.equals(state) ? SEV_INFO : SEV_WARN,
                message, p));
    }

    // Applies the flap budget shared by up, down and handshake
    private void tunnelEvent(List<Event> out, Observation o, Event e) {
        tunnelBudget.pass(out, o.nowMs, e);
    }

    /** At most FLAP_MAX events per FLAP_WINDOW_MS; the dropped ones are counted and reported with the next. */
    private static final class Budget {
        private final List<Long> sent = new ArrayList<>();
        private int suppressed;

        void pass(List<Event> out, long now, Event e) {
            for (int i = sent.size() - 1; i >= 0; i--) {
                if (now - sent.get(i) > FLAP_WINDOW_MS) {
                    sent.remove(i);
                }
            }
            if (sent.size() >= FLAP_MAX) {
                suppressed++;
                return;
            }
            sent.add(now);
            if (suppressed > 0) {
                e.payload.put("suppressed", suppressed);
                suppressed = 0;
            }
            out.add(e);
        }
    }

    // ---- enrolment ----------------------------------------------------------------------------------------------

    /**
     * One answer or give-up from the registrar. httpStatus is 0 when there was none. Returns zero or one events.
     */
    public List<Event> enrollment(long nowMs, boolean ok, String address, String publicKey, int httpStatus,
                                  String reason) {
        attempts++;
        List<Event> out = new ArrayList<>();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("ok", ok);
        if (ok) {
            if (Boolean.TRUE.equals(lastEnrollOk) && address != null && address.equals(lastEnrollAddress)) {
                return out;
            }
            lastEnrollOk = true;
            lastEnrollAddress = address;
            lastEnrollReason = null;
            if (address != null) {
                p.put("address", address);
            }
        } else {
            String r = cut(reason == null ? "unknown" : reason);
            boolean same = Boolean.FALSE.equals(lastEnrollOk) && r.equals(lastEnrollReason);
            if (same && nowMs - lastEnrollFailEventMs < ENROLL_FAIL_REPEAT_MS) {
                return out;
            }
            lastEnrollOk = false;
            lastEnrollReason = r;
            lastEnrollFailEventMs = nowMs;
            p.put("reason", r);
        }
        if (publicKey != null) {
            p.put("publicKey", publicKey);
        }
        if (httpStatus > 0) {
            p.put("httpStatus", httpStatus);
        }
        p.put("attempt", attempts);
        out.add(new Event("launcher.vpn.enrolled", ok ? SEV_INFO : SEV_WARN,
                ok ? "VPN enrolled: address " + address : "VPN enrollment failed: " + p.get("reason"), p));
        return out;
    }

    // ---- always-on ----------------------------------------------------------------------------------------------

    /** The keeper asked the system to set (enabled) or clear the always-on VPN; ok false = it failed. */
    public List<Event> alwaysOnAsked(long nowMs, boolean enabled, boolean ok, String reason) {
        List<Event> out = new ArrayList<>();
        if (ok) {
            lastAlwaysOnFailure = null;
            wantedHold = enabled;
            heldBefore = enabled;
            alwaysOnBudget.pass(out, nowMs, alwaysOnEvent(enabled, true, null));
        } else {
            String r = cut(reason == null ? "unknown" : reason);
            if (!r.equals(lastAlwaysOnFailure)) {
                lastAlwaysOnFailure = r;
                alwaysOnBudget.pass(out, nowMs, alwaysOnEvent(enabled, false, r));
            }
        }
        return out;
    }

    // The system stopped holding the always-on VPN although we set it: someone cleared it (lost)
    private void alwaysOnObserved(List<Event> out, Observation o) {
        if (wantedHold && o.wanted && Boolean.TRUE.equals(heldBefore) && !o.alwaysOnHeld) {
            heldBefore = false;
            wantedHold = false;
            alwaysOnBudget.pass(out, o.nowMs, alwaysOnEvent(true, false, "lost"));
        } else if (o.alwaysOnHeld) {
            heldBefore = true;
            wantedHold = o.wanted;
        }
    }

    private static Event alwaysOnEvent(boolean enabled, boolean ok, String reason) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("enabled", enabled);
        p.put("lockdown", false);
        p.put("ok", ok);
        if (reason != null) {
            p.put("reason", reason);
        }
        String message = ok ? (enabled ? "Always-on VPN set" : "Always-on VPN cleared")
                : "Always-on VPN " + (enabled ? "not set: " : "not cleared: ") + reason;
        return new Event("launcher.vpn.alwaysOn", ok ? SEV_INFO : SEV_WARN, message, p);
    }

    private static String cut(String s) {
        return s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT);
    }
}
