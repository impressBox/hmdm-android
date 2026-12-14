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
package com.hmdm.launcher.impressbox.adb;

import com.hmdm.launcher.impressbox.shell.AdbPortProof;

/** How the three states of adbd's classic TCP port are named in status, in the adbSession result and in the log, and what each allows. */
public final class PortStates {

    public static final String PROVEN = "proven";
    public static final String ANSWERS_UNPROVEN = "answersUnproven";
    public static final String NOT_LISTENING = "notListening";

    private PortStates() {
    }

    public static String wireName(AdbPortProof.State s) {
        switch (s) {
            case PROVEN:
                return PROVEN;
            case UNPROVEN:
                return ANSWERS_UNPROVEN;
            default:
                return NOT_LISTENING;
        }
    }

    /** Wireless debugging is switched on only when nothing answers on the port. A port that answers but is unproven (our key is not yet authorised) is not a reason. */
    public static boolean mayEnableWireless(AdbPortProof.State s, boolean sdkAtLeastR, boolean secureSettings) {
        return s == AdbPortProof.State.CLOSED && sdkAtLeastR && secureSettings;
    }

    public static String describe(AdbPortProof.State s, int port) {
        switch (s) {
            case PROVEN:
                return "adbd listens on port " + port;
            case UNPROVEN:
                return "port " + port + " answers but is not proved to be adbd (the launcher key may not be authorised yet)";
            default:
                return "adbd does not listen on port " + port;
        }
    }
}
