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

package com.hmdm.launcher.impressbox.command.player;

/**
 * Which method a restart uses. {@code auto} takes the strongest the device has: forceStop (L2, the local ADB client,
 * P3.7), else hide (L0), else killBackground. An explicit forceStop without L2 is NEEDS_PRIVILEGE, never a silent
 * downgrade. L0 is already checked by the executor, so hide and killBackground are always allowed here.
 */
public final class RestartMethodChooser {

    public static final class Choice {
        /** The method to run, null when refused. */
        public final RestartMethod method;
        /** True when the refusal is NEEDS_PRIVILEGE (otherwise BAD_ARGUMENT). */
        public final boolean needsPrivilege;
        public final String message;

        private Choice(RestartMethod method, boolean needsPrivilege, String message) {
            this.method = method;
            this.needsPrivilege = needsPrivilege;
            this.message = message;
        }
    }

    private RestartMethodChooser() {
    }

    public static Choice choose(RestartMethod requested, boolean hasShellLevel) {
        if (requested == null) {
            return new Choice(null, false, "unknown restart method");
        }
        switch (requested) {
            case FORCE_STOP:
                return hasShellLevel ? ok(RestartMethod.FORCE_STOP)
                        : new Choice(null, true, "forceStop needs the shell level (L2), this device has not reached it");
            case AUTO:
                return ok(hasShellLevel ? RestartMethod.FORCE_STOP : RestartMethod.HIDE);
            default:
                return ok(requested);
        }
    }

    private static Choice ok(RestartMethod m) {
        return new Choice(m, false, "");
    }
}
