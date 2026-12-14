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

package com.hmdm.launcher.impressbox.firstaid;

import com.hmdm.launcher.impressbox.events.EventDocuments;
import com.hmdm.launcher.impressbox.events.EventSpec;

import java.util.LinkedHashMap;
import java.util.Map;

/** The launcher.firstaid.decision event (docs/launcher-events.json). Pure; the example of the contract is reproduced by a test. */
public final class FirstAidEvents {

    public static final String TYPE = "launcher.firstaid.decision";
    /** The fixed actor of every first-aid event and command. */
    public static final String ACTOR = "launcher-first-aid";

    private FirstAidEvents() {
    }

    public static EventSpec decision(FirstAidDecision d, String pkg) {
        if (d.reflex == null) {
            return special(d, pkg);
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("reflex", d.reflex.wire);
        p.put("mode", d.mode.wire);
        p.put("decision", d.decisionWire());
        p.put("action", d.action.command);
        p.put("actor", ACTOR);
        p.put("decisionId", d.decisionId);
        p.put("pkg", pkg);
        Map<String, Object> ev = new LinkedHashMap<>();
        switch (d.reflex) {
            case PLAYER_GONE:
                ev.put("goneSec", d.conditionSec);
                break;
            case NOT_IN_FRONT:
                ev.put("behindSec", d.conditionSec);
                break;
            default:
                ev.put("silentSec", d.conditionSec);
                break;
        }
        if (d.foregroundPackage != null) {
            ev.put("foregroundPackage", d.foregroundPackage);
        }
        ev.put("playerRunning", d.playerRunning);
        p.put("evidence", ev);
        p.put("restartsLastHour", d.restartsLastHour);
        p.put("capPerHour", d.capPerHour);
        if (d.sinceLastActionSec != null) {
            p.put("sinceLastRestartSec", d.sinceLastActionSec);
        }
        return new EventSpec(TYPE, EventDocuments.SEVERITY_WARN, message(d), p);
    }

    // paused and noHealthPort: no reflex fired, so no reflex, action or evidence; the reason says why nothing happened
    private static EventSpec special(FirstAidDecision d, String pkg) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("mode", d.mode.wire);
        p.put("decision", d.decisionWire());
        p.put("actor", ACTOR);
        p.put("decisionId", d.decisionId);
        p.put("pkg", pkg);
        if (d.reason != null) {
            p.put("reason", d.reason);
        }
        p.put("restartsLastHour", d.restartsLastHour);
        p.put("capPerHour", d.capPerHour);
        if (d.sinceLastActionSec != null) {
            p.put("sinceLastRestartSec", d.sinceLastActionSec);
        }
        String text = d.kind == FirstAidDecision.Kind.PAUSED
                ? "First aid (" + d.mode.wire + "): paused, " + d.reason
                : "First aid (" + d.mode.wire + "): the player's health port has never answered for this version, no reflex armed";
        return new EventSpec(TYPE, EventDocuments.SEVERITY_INFO, text, p);
    }

    /** True when the player is healthy again: the command succeeded and its own check saw a healthy player. */
    public static boolean recovered(boolean commandOk, com.fasterxml.jackson.databind.JsonNode data) {
        return commandOk && data != null && data.path("healthy").asBoolean(false);
    }

    public static final String RESULT_TYPE = "launcher.firstaid.result";

    /** After an act-mode action: did the player come back. {@code method} may be null (the command did not run). */
    public static EventSpec result(FirstAidDecision d, boolean recovered, String method, long afterSec, String detail) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("decisionId", d.decisionId);
        p.put("reflex", d.reflex.wire);
        p.put("actor", ACTOR);
        if (method != null) {
            p.put("method", method);
        }
        p.put("recovered", recovered);
        p.put("afterSec", afterSec);
        if (!recovered && detail != null) {
            p.put("detail", detail.length() > 300 ? detail.substring(0, 300) : detail);
        }
        boolean start = d.action == FirstAidDecision.Action.START;
        String message = recovered
                ? "First aid: player " + (start ? "started" : "restarted") + ", healthy after " + afterSec + " s"
                : "First aid: player " + (start ? "start" : "restart") + " did not recover after " + afterSec + " s";
        return new EventSpec(RESULT_TYPE, recovered ? EventDocuments.SEVERITY_INFO : EventDocuments.SEVERITY_ERROR,
                message, p);
    }

    /** The method text of the result event: what the player command reports, in the words of the contract. */
    public static String methodOf(FirstAidDecision.Action action, String commandMethod) {
        if (action == FirstAidDecision.Action.START) {
            return "startActivity";
        }
        if (commandMethod == null) {
            return null;
        }
        return "forceStop".equals(commandMethod) ? "forceStopAndStart" : commandMethod;
    }

    static String message(FirstAidDecision d) {
        String what;
        switch (d.reflex) {
            case PLAYER_GONE:
                what = "player gone for " + d.conditionSec + " s";
                break;
            case NOT_IN_FRONT:
                what = "player not in front for " + d.conditionSec + " s";
                break;
            default:
                what = "player health silent for " + d.conditionSec + " s";
                break;
        }
        String verb = d.action == FirstAidDecision.Action.START ? "start" : "restart";
        String tail;
        switch (d.kind) {
            case WOULD_ACT:
                tail = "would " + verb;
                break;
            case ACT:
                tail = verb + "ing";
                break;
            case SKIPPED_CAP:
                tail = "not done, " + d.capPerHour + " per hour already used";
                break;
            case SKIPPED_BUSY:
                tail = "not done, the earlier first-aid command is still running";
                break;
            default:
                tail = "not done, too soon after the last one";
                break;
        }
        return "First aid (" + d.mode.wire + "): " + what + ", " + tail;
    }
}
