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

/** One look at the player (see FirstAidKeeper). Times: {@code monoMs} is elapsed realtime, {@code wallMs} the clock. */
public final class FirstAidObservation {

    public enum Process { PRESENT, GONE, UNKNOWN }

    public final long monoMs;
    public final long wallMs;
    public final String playerPackage;
    /** GONE only when the process list is trustworthy and has no process of the player. */
    public final Process process;
    /** The HealthServer on 127.0.0.1:3050 answered /status. */
    public final boolean healthy;
    /** The player is in front: true / false when known, null when the launcher cannot tell. */
    public final Boolean playerInFront;
    /** The package in front when known (usage access), else null. */
    public final String topPackage;

    public FirstAidObservation(long monoMs, long wallMs, String playerPackage, Process process, boolean healthy,
                               Boolean playerInFront, String topPackage) {
        this.monoMs = monoMs;
        this.wallMs = wallMs;
        this.playerPackage = playerPackage;
        this.process = process;
        this.healthy = healthy;
        this.playerInFront = playerInFront;
        this.topPackage = topPackage;
    }
}
