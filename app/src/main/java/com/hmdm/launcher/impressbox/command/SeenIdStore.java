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
 * The ids of the commands that reached step 6 of the verification, each kept until its {@code exp} (plus the clock
 * tolerance) has passed by the monotonic server clock, and the highest {@code iat} ever accepted (a high-water mark
 * that survives restarts). Bounded: when the store is full of live ids it refuses new ones instead of forgetting a
 * live id. The check and the store are one step.
 */
public interface SeenIdStore {

    enum Add {
        /** Stored (and on disk, for a persistent store). */
        ADDED,
        /** The id is already stored. */
        DUPLICATE,
        /** The store holds as many live ids as its capacity: nothing was stored, nothing was forgotten. */
        FULL,
        /** The id could not be stored (disk refused the write, or the id is not storable): the command is refused (FAILED "state not writable", never executed). */
        UNSAVED
    }

    /**
     * @param iat        the command's signing time, raises the high-water mark when stored
     * @param exp        the command's expiry; the id is kept until {@code exp + tolerance < nowSeconds}
     * @param nowSeconds server time now, used to drop ids that can no longer pass the expiry check
     */
    Add add(String id, long iat, long exp, long nowSeconds);

    /** The highest {@code iat} of any command stored by {@link #add}; 0 when there is none. */
    long iatMark();
}
