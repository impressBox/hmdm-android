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
 * What the Android side knows at this tick that is not the player itself: the facts the pure rules need to stay out of
 * a person's way and to know whether the health port can be trusted. Plain data, no Android.
 */
public final class FirstAidSnapshot {

    /** Kiosk mode is required now: configured and not suspended on purpose ({@code ProUtils.kioskModeRequired}). */
    public final boolean kioskRequired;
    /** An on-demand ADB session is open. */
    public final boolean adbSessionOpen;
    /** One of the launcher's own admin or settings screens is in front. */
    public final boolean adminScreenInFront;
    /** {@code PowerManager.isInteractive()}: the display is on. */
    public final boolean displayInteractive;
    /** Milliseconds since an operator startPlayer, restartPlayer or exec, null when there was none. */
    public final Long operatorCommandAgoMs;
    /** /status of this package and versionCode has answered at least once (persisted). */
    public final boolean healthPortSeen;
    /** A first-aid command is still running (act mode cannot start another). */
    public final boolean actionBusy;
    /** The configuration itself has kiosk mode off. False while kiosk mode is only suspended on purpose. */
    public final boolean kioskOffByConfig;
    /** An app is known to be in front that is not the player, the launcher, a home screen or an allowed package. */
    public final boolean otherAppInFront;

    public FirstAidSnapshot(boolean kioskRequired, boolean adbSessionOpen, boolean adminScreenInFront,
                            boolean displayInteractive, Long operatorCommandAgoMs, boolean healthPortSeen,
                            boolean actionBusy) {
        this(kioskRequired, adbSessionOpen, adminScreenInFront, displayInteractive, operatorCommandAgoMs, healthPortSeen,
                actionBusy, false, false);
    }

    public FirstAidSnapshot(boolean kioskRequired, boolean adbSessionOpen, boolean adminScreenInFront,
                            boolean displayInteractive, Long operatorCommandAgoMs, boolean healthPortSeen,
                            boolean actionBusy, boolean kioskOffByConfig, boolean otherAppInFront) {
        this.kioskRequired = kioskRequired;
        this.adbSessionOpen = adbSessionOpen;
        this.adminScreenInFront = adminScreenInFront;
        this.displayInteractive = displayInteractive;
        this.operatorCommandAgoMs = operatorCommandAgoMs;
        this.healthPortSeen = healthPortSeen;
        this.actionBusy = actionBusy;
        this.kioskOffByConfig = kioskOffByConfig;
        this.otherAppInFront = otherAppInFront;
    }

    /** Nothing pauses, the health port is known: what the rules assumed before the snapshot existed. */
    public static FirstAidSnapshot unrestricted() {
        return new FirstAidSnapshot(true, false, false, true, null, true, false);
    }

    /** {@link #pauseReason(long, boolean)} for a configuration without {@code first_aid_without_kiosk}. */
    public String pauseReason(long graceMs) {
        return pauseReason(graceMs, false);
    }

    /**
     * The reason first aid must keep out of the way now, null when it may act. First match wins, in this order.
     * {@code withoutKiosk} lets it work where the configuration has kiosk mode off, never while kiosk is suspended.
     */
    public String pauseReason(long graceMs, boolean withoutKiosk) {
        if (!kioskRequired && !(withoutKiosk && kioskOffByConfig)) {
            return "kioskNotRequired";
        }
        if (adbSessionOpen) {
            return "adbSession";
        }
        if (adminScreenInFront) {
            return "adminScreen";
        }
        if (!displayInteractive) {
            return "displayOff";
        }
        if (operatorCommandAgoMs != null && operatorCommandAgoMs < graceMs) {
            return "operatorCommand";
        }
        if (!kioskRequired && otherAppInFront) {
            return "otherApp";
        }
        return null;
    }
}
