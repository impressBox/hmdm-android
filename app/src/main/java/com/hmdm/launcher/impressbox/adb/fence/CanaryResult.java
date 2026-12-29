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

/**
 * One canary connect, read without root: the launcher connects to a local port where its own listener runs.
 * REFUSED = the rule of that half is loaded; ACCEPTED = it is gone; UNKNOWN = the launcher could not listen or the
 * connect timed out (reported, never taken as "gone").
 */
public enum CanaryResult {
    REFUSED, ACCEPTED, UNKNOWN;

    public String wire() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
