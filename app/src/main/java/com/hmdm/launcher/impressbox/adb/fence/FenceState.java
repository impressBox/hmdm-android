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
package com.hmdm.launcher.impressbox.adb.fence;

/** The value of {@code adb.fence.state} in the heartbeat and in the {@code launcher.adb.fence} event. */
public enum FenceState {
    OFF("off"), WATCHING("watching"), APPLIED("applied"), REAPPLIED("reapplied"),
    MISSING_DEFERRED("missing_deferred"), FAILED("failed");

    public final String wire;

    FenceState(String wire) {
        this.wire = wire;
    }
}
