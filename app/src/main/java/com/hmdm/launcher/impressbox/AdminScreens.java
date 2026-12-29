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

package com.hmdm.launcher.impressbox;

import java.util.HashSet;
import java.util.Set;

/**
 * Which of the launcher's own screens other than the main one (settings, set-up, error details) are in front now. The
 * activity callbacks of the application tell it; first aid does not touch the player while someone is on one of them.
 */
public final class AdminScreens {

    private static final AdminScreens SHARED = new AdminScreens();

    public static AdminScreens shared() {
        return SHARED;
    }

    private final Set<Integer> resumed = new HashSet<>();

    /** An activity of the launcher came to the front. {@code admin} is false for the main screen. */
    public synchronized void resumed(Object activity, boolean admin) {
        if (admin) {
            resumed.add(System.identityHashCode(activity));
        }
    }

    /** The activity left the front or was destroyed. */
    public synchronized void gone(Object activity) {
        resumed.remove(System.identityHashCode(activity));
    }

    public synchronized boolean inFront() {
        return !resumed.isEmpty();
    }
}
