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
package com.hmdm.launcher.impressbox.status;

import java.util.List;
import java.util.Map;

/**
 * What the launcher knows about itself and the device at one moment (the payload of launcher.status, docs/launcher-events.json).
 * Plain data: null means "unknown" and the field is left out of the document. Filled by {@link StatusCollector}, turned into a
 * payload by {@link StatusPayload}. Public fields on purpose: this is a bag of values, not an object with rules.
 */
public final class StatusSnapshot {

    public long uptimeMs;
    /** Settings.Global.BOOT_COUNT; null when the device has none. */
    public Long bootCount;
    /** Moment of the boot, UTC seconds (now minus uptime). Null when the clock is not trusted. */
    public Long bootEpoch;
    public boolean deviceOwner;
    /** release | lab | unit-test | unknown: the kind of this build (BuildConfig.COMMAND_BUILD_KIND). */
    public String buildKind;
    /** player | computed-mac | computed-serial | computed-androidid; null when there is no deviceId yet. */
    public String deviceIdSource;
    /** owner | shell | root | none. */
    public String level;
    public List<String> permissions;
    public List<String> vendorAdapters;
    public String homePackage;
    public String foregroundPackage;
    public Boolean kiosk;

    public Player player;
    /** The "vpn" object, from VpnStatusSnapshot.toMap(); null when unknown. */
    public Map<String, Object> vpn;
    public Adb adb;
    public Storage storage;
    public Memory memory;
    public Network network;
    public Mdm mdm;
    public FirstAid firstAid;
    public Queue queue;

    public static final class Player {
        public String pkg;
        public boolean installed;
        public boolean enabled;
        public String version;
        public Boolean running;
    }

    public static final class Adb {
        /** keep | on_demand | off. */
        public String adbMode;
        public boolean adbEnabled;
        public int tcpPort;
        /** proven | answersUnproven | notListening: tcpPort is 5555 only when proven. */
        public String tcpPortState;
        public Boolean wirelessDebugging;
        public boolean sessionOpen;
        /** UTC seconds, only while a session is open. */
        public Long expiresAt;
        /** The launcher's own ADB key as an adb_keys line (P3.7); null when it could not be made. Public half only. */
        public String publicKey;
        /** The ADB exposure report (AdbExposure.toMap): whether adbd asks for a key and where it answers; null when not measured. */
        public Map<String, Object> exposure;
        /** The adbd port restriction (FenceReport map); null while adb_firewall is off and no rules were ever loaded. */
        public Map<String, Object> fence;
    }

    public static final class Storage {
        public long freeBytes;
        public long totalBytes;
    }

    public static final class Memory {
        public long availBytes;
        public long totalBytes;
        public boolean low;
    }

    public static final class Network {
        /** ethernet | wifi | cellular | none. */
        public String type;
        public boolean validated;
    }

    public static final class Mdm {
        public Long lastSyncAgeSec;
        public int failuresInRow;
    }

    public static final class FirstAid {
        public String mode;
        public int restartsLastHour;
    }

    public static final class Queue {
        public int pending;
        public Long droppedSinceBoot;
    }
}
