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
package com.hmdm.launcher.impressbox.identity;

/**
 * Which deviceId the launcher puts on its events (P5.2): the one the player reported through the local API when there is a
 * valid one, otherwise the one computed from MAC, serial or Android ID (P1.11). Pure Java.
 */
public final class DeviceIdResolver {

    public static final String SOURCE_PLAYER = "player";
    public static final String SOURCE_COMPUTED_MAC = "computed-mac";
    public static final String SOURCE_COMPUTED_SERIAL = "computed-serial";
    public static final String SOURCE_COMPUTED_ANDROID_ID = "computed-androidid";

    /** The chosen id and where it came from. */
    public static final class Choice {
        public final String deviceId;
        /** One of the SOURCE_ constants. */
        public final String source;

        Choice(String deviceId, String source) {
            this.deviceId = deviceId;
            this.source = source;
        }
    }

    private DeviceIdResolver() {}

    /** The player's value first (when it is valid), then the computed one; null when there is neither. */
    public static Choice choose(String reported, PlayerDeviceId.Seed computed) {
        if (PlayerDeviceId.validReported(reported)) {
            return new Choice(reported, SOURCE_PLAYER);
        }
        if (computed == null) {
            return null;
        }
        return new Choice(PlayerDeviceId.deviceId(computed), computedSource(computed.source));
    }

    public static String computedSource(PlayerDeviceId.Source source) {
        switch (source) {
            case MAC:
                return SOURCE_COMPUTED_MAC;
            case SERIAL:
                return SOURCE_COMPUTED_SERIAL;
            default:
                return SOURCE_COMPUTED_ANDROID_ID;
        }
    }
}
