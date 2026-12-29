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

/** What the rules decided at one tick. Pure data; {@link FirstAidKeeper} turns it into an event and, in act mode, a command. */
public final class FirstAidDecision {

    public enum Reflex {
        PLAYER_GONE("playerGone"), NOT_IN_FRONT("notInFront"), HEALTH_SILENT("healthSilent");

        public final String wire;

        Reflex(String wire) {
            this.wire = wire;
        }
    }

    public enum Action {
        START("startPlayer"), RESTART("restartPlayer");

        public final String command;

        Action(String command) {
            this.command = command;
        }
    }

    public enum Kind {
        /** Nothing to do (also: nothing to report). */
        NONE,
        /** Observe mode: this is what act mode would do now. */
        WOULD_ACT,
        /** Act mode: run {@link #action} now. */
        ACT,
        /** A reflex fired but the hourly cap stopped it. */
        SKIPPED_CAP,
        /** A reflex fired but the time since the last action is too short (two-minute rule). */
        SKIPPED_COOLDOWN,
        /** A reflex fired but the previous first-aid command is still running; nothing was counted. */
        SKIPPED_BUSY,
        /** First aid keeps out of a person's way (see {@link #reason}); no timer runs. */
        PAUSED,
        /** The player's health port has never answered for this package and version: the silence proves nothing. */
        NO_HEALTH_PORT
    }

    public static final FirstAidDecision NONE = new FirstAidDecision(Kind.NONE, null, null, null, null, 0, 0, 0, null,
            null, false, null);

    public final Kind kind;
    public final Reflex reflex;
    public final Action action;
    public final FirstAidMode mode;
    public final String decisionId;
    /** Seconds the condition had lasted: goneSec (playerGone), behindSec (notInFront), silentSec (healthSilent). */
    public final long conditionSec;
    public final int restartsLastHour;
    public final int capPerHour;
    /** Seconds since the last action, null when there was none (since the launcher started or the history began). */
    public final Long sinceLastActionSec;
    public final String foregroundPackage;
    /** The health port answers (false for every reflex that fires; kept for the evidence object). */
    public final boolean playerRunning;
    /** Why first aid paused (kind PAUSED): kioskNotRequired | adbSession | adminScreen | displayOff | operatorCommand |
     * otherApp. */
    public final String reason;

    FirstAidDecision(Kind kind, Reflex reflex, Action action, FirstAidMode mode, String decisionId, long conditionSec,
                     int restartsLastHour, int capPerHour, Long sinceLastActionSec,
                     String foregroundPackage, boolean playerRunning, String reason) {
        this.reason = reason;
        this.kind = kind;
        this.reflex = reflex;
        this.action = action;
        this.mode = mode;
        this.decisionId = decisionId;
        this.conditionSec = conditionSec;
        this.restartsLastHour = restartsLastHour;
        this.capPerHour = capPerHour;
        this.sinceLastActionSec = sinceLastActionSec;
        this.foregroundPackage = foregroundPackage;
        this.playerRunning = playerRunning;
    }

    /** The decision text of the event: wouldStart | wouldRestart | start | restart | skippedCap | skippedCooldown. */
    public String decisionWire() {
        switch (kind) {
            case WOULD_ACT:
                return action == Action.START ? "wouldStart" : "wouldRestart";
            case ACT:
                return action == Action.START ? "start" : "restart";
            case SKIPPED_CAP:
                return "skippedCap";
            case SKIPPED_COOLDOWN:
                return "skippedCooldown";
            case SKIPPED_BUSY:
                return "skippedBusy";
            case PAUSED:
                return "paused";
            case NO_HEALTH_PORT:
                return "noHealthPort";
            default:
                return "none";
        }
    }

    public boolean report() {
        return kind != Kind.NONE;
    }
}
