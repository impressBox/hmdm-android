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

package com.hmdm.launcher.impressbox.command.diag;

/**
 * What the runner needs from the device. The Android implementation reads the system; tests give canned text.
 * Every reader may throw: the runner turns that into a FAILED section.
 */
public interface DiagSource {

    String READ_LOGS = "READ_LOGS";
    String DUMP = "DUMP";
    int EXIT_REASONS_MIN_SDK = 30;

    int sdk();

    /** Whether the launcher holds the permission (checkSelfPermission). Never asks for it. */
    boolean holds(String permission);

    String status() throws Exception;

    String packages() throws Exception;

    String storage() throws Exception;

    String network() throws Exception;

    String permissions() throws Exception;

    /** The launcher's own lines: the last plan.logcatLines lines (since plan.sinceMinutes), unmasked. */
    String logcatOwn(DiagPlan plan) throws Exception;

    /** All lines of all apps, only called when READ_LOGS is held, unmasked. */
    String logcatAll(DiagPlan plan) throws Exception;

    /** The player's exit reasons, only called on sdk 30+ with DUMP held. */
    String exitReasons() throws Exception;
}
