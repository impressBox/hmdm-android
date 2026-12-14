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

package com.hmdm.launcher.impressbox.command;

/**
 * The ids that reached step 6 of the verification. The real implementation (P3.2) keeps them on disk; the verifier
 * only needs this contract: bounded, and the check and the store are one step.
 */
public interface SeenIdStore {
    /** Stores the id and returns true; returns false (and changes nothing) when it is already there. */
    boolean addIfAbsent(String id);
}
