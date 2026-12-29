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

import android.annotation.SuppressLint;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The one serial function of the launcher: {@code Build.getSerial()} (API 26+; the device owner may read it on 29+,
 * the READ_PHONE_STATE grant covers 26-28), then the system properties {@code ril.serialnumber} and
 * {@code ro.serialno}, then {@code Build.SERIAL}. A SecurityException, an error or the placeholder "unknown" moves
 * on to the next source; null when none gives a serial. {@code DeviceInfoProvider} (what HMDM shows) and the command
 * verifier both call {@link #read()}, so the signer, which takes the serial from HMDM, and the verifier see the same
 * value on every Android level.
 */
public final class AndroidDeviceSerial implements DeviceSerial {

    @Override
    public String serial() {
        return read();
    }

    /** The serial of this device, or null. */
    @SuppressLint("MissingPermission")
    public static String read() {
        List<Supplier<String>> chain = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            chain.add(Build::getSerial);
        }
        chain.add(() -> systemProperty("ril.serialnumber"));
        chain.add(() -> systemProperty("ro.serialno"));
        chain.add(() -> Build.SERIAL);
        return DeviceSerial.firstUsable(chain);
    }

    private static String systemProperty(String name) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            return (String) c.getMethod("get", String.class).invoke(null, name);
        } catch (Exception e) {
            return null;
        }
    }
}
