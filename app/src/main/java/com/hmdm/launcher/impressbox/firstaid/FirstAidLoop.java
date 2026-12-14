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

/**
 * One first-aid tick without Android: reads the settings, looks at the player, asks {@link FirstAidRules}, and hands the
 * decision to the report and (act mode) the action. It knows nothing about the log pipeline: the ticker calls it
 * whenever first_aid_mode is not off, with or without a log server.
 */
public final class FirstAidLoop {

    public interface Environment {
        /** The settings now (mode, waiting times, whether a player is expected). */
        FirstAidConfig config();

        /** One look at the player. Only called when the mode is not off and a player is expected. */
        FirstAidObservation observe();

        /** The facts around the player at this tick; read after {@link #observe}. */
        FirstAidSnapshot snapshot();
    }

    public interface Sink {
        /** A decision to report (observe: what act would do; act: before the action). */
        void report(FirstAidDecision decision, String playerPackage);

        /** Act mode: run the action now. */
        void act(FirstAidDecision decision);
    }

    private final FirstAidRules rules;
    private final Environment environment;
    private final Sink sink;
    private volatile String mode = FirstAidMode.OFF.wire;

    public FirstAidLoop(FirstAidRules rules, Environment environment, Sink sink) {
        this.rules = rules;
        this.environment = environment;
        this.sink = sink;
    }

    /** The mode in force at the last tick. */
    public String mode() {
        return mode;
    }

    public int actionsLastHour(long wallMs) {
        return rules.actionsLastHour(wallMs);
    }

    public void tick() {
        FirstAidConfig cfg = environment.config();
        mode = cfg.mode.wire;
        if (cfg.mode == FirstAidMode.OFF || !cfg.playerExpected) {
            rules.tick(cfg, null); // the rules end their timers before they look at the observation
            return;
        }
        FirstAidObservation obs = environment.observe();
        FirstAidDecision d = rules.tick(cfg, obs, environment.snapshot());
        if (!d.report()) {
            return;
        }
        sink.report(d, obs.playerPackage);
        if (d.kind == FirstAidDecision.Kind.ACT) {
            sink.act(d);
        }
    }
}
