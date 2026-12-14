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

import android.os.Build;

/**
 * Reads the serial with {@code Build.getSerial()} (API 26+; the device owner may read it on 29+, the READ_PHONE_STATE
 * grant covers 26-28) and {@code Build.SERIAL} below. A SecurityException, an error or the placeholder "unknown"
 * is "no serial".
 */
final class AndroidDeviceSerial implements DeviceSerial {

    @Override
    public String serial() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                return DeviceSerial.clean(Build.getSerial());
            }
            return DeviceSerial.clean(Build.SERIAL);
        } catch (RuntimeException e) { // includes SecurityException
            return null;
        }
    }
}
