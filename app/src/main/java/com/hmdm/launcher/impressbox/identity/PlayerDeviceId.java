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

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Port of the impress player's device ID (impress-player app/android/helpers/index.ts getSeedString / getDeviceId /
 * getDevicePin; identical on origin/master and origin/feat/adcore, they differ only in error logging).
 * Pure Java, no Android imports; the Android glue is PlayerDeviceIdProvider.
 *
 * Player algorithm:
 *   seed = upper-case of the first valid of: MAC, serial number, Android ID (otherwise a random ID, not reproducible)
 *   hash = SHA-256 (UTF-8) of the seed, 32 bytes
 *   deviceId = last 14 bytes, each mapped to ID_ALPHABET[b % 36]  (b unsigned)
 *   pin      = first 12 bytes, each mapped to PIN_ALPHABET[b % 62]
 * Valid MAC: not null, not "" and not "02:00:00:00:00:00" (no other check, "00:00:00:00:00:00" is accepted).
 * Valid serial: not "" and not "unknown". Valid Android ID: not null and not "".
 * Nothing is trimmed, as in the player.
 */
public final class PlayerDeviceId {

    public static final String ID_ALPHABET = "1234567890ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    public static final String PIN_ALPHABET = "1234567890abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    public static final int ID_LENGTH = 14;

    /** The placeholder Android returns instead of the real MAC. */
    public static final String PLACEHOLDER_MAC = "02:00:00:00:00:00";

    /**
     * Highest Android API level on which the player can read the wlan0 MAC (react-native-device-info 10.14.0
     * getMacAddressSync: WifiInfo placeholder, then NetworkInterface "wlan0" getHardwareAddress; the player targets SDK 32,
     * and Android 10+ returns null to normal apps for that). Derived from the Android docs, to be confirmed on a lab box (P5.2).
     */
    public static final int PLAYER_MAC_MAX_SDK = 28;

    /**
     * Highest API level on which the player reads a serial number: Build.SERIAL below 26, from 26 Build.getSerial()
     * needs READ_PHONE_STATE, which the player's manifest removes (tools:node="remove"), so it gets "unknown".
     */
    public static final int PLAYER_SERIAL_MAX_SDK = 25;

    public enum Source { MAC, SERIAL, ANDROID_ID }

    /** The chosen seed and where it came from. */
    public static final class Seed {
        public final Source source;
        /** Already upper-cased, exactly what the player hashes. */
        public final String value;

        Seed(Source source, String value) {
            this.source = source;
            this.value = value;
        }
    }

    private PlayerDeviceId() {}

    public static boolean playerSeesMac(int sdkInt) {
        return sdkInt <= PLAYER_MAC_MAX_SDK;
    }

    public static boolean playerSeesSerial(int sdkInt) {
        return sdkInt <= PLAYER_SERIAL_MAX_SDK;
    }

    public static boolean validMac(String mac) {
        return mac != null && !mac.isEmpty() && !PLACEHOLDER_MAC.equals(mac);
    }

    public static boolean validSerial(String serial) {
        return serial != null && !serial.isEmpty() && !"unknown".equals(serial);
    }

    public static boolean validAndroidId(String id) {
        return id != null && !id.isEmpty();
    }

    /**
     * True for an ID the player itself reports through the local API (P5.2): exactly what getDeviceId produces, 14 characters of
     * ID_ALPHABET (digits and upper-case letters). The player's error fallback "U-..." and anything else is refused, because
     * manage would not find the device's logs under a made-up key anyway. No trimming: the player must send the exact string.
     */
    public static boolean validReported(String id) {
        if (id == null || id.length() != ID_LENGTH) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            if (ID_ALPHABET.indexOf(id.charAt(i)) < 0) {
                return false;
            }
        }
        return true;
    }

    /** First valid input in the player's order, or null if none (the player then invents a random ID). */
    public static Seed seed(String mac, String serial, String androidId) {
        if (validMac(mac)) {
            return new Seed(Source.MAC, mac.toUpperCase(Locale.ROOT));
        }
        if (validSerial(serial)) {
            return new Seed(Source.SERIAL, serial.toUpperCase(Locale.ROOT));
        }
        if (validAndroidId(androidId)) {
            return new Seed(Source.ANDROID_ID, androidId.toUpperCase(Locale.ROOT));
        }
        return null;
    }

    /** 14 characters from ID_ALPHABET, or null for a null seed. */
    public static String deviceId(Seed seed) {
        if (seed == null) {
            return null;
        }
        byte[] hash = sha256(seed.value);
        StringBuilder sb = new StringBuilder(ID_LENGTH);
        for (int i = hash.length - ID_LENGTH; i < hash.length; i++) {
            sb.append(ID_ALPHABET.charAt((hash[i] & 0xff) % ID_ALPHABET.length()));
        }
        return sb.toString();
    }

    /** 12 characters from PIN_ALPHABET, or null for a null seed. Kept for tests and tooling; the launcher does not send it. */
    public static String pin(Seed seed) {
        if (seed == null) {
            return null;
        }
        byte[] hash = sha256(seed.value);
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < 12; i++) {
            sb.append(PIN_ALPHABET.charAt((hash[i] & 0xff) % PIN_ALPHABET.length()));
        }
        return sb.toString();
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(Charset.forName("UTF-8")));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
