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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.function.Supplier;

public class DeviceSerialChainTest {

    @SafeVarargs
    private static String first(Supplier<String>... c) {
        return DeviceSerial.firstUsable(Arrays.asList(c));
    }

    @Test
    public void takesTheFirstRealSerialAndSkipsPlaceholders() {
        assertEquals("REAL1", first(() -> "unknown", () -> "", () -> null, () -> " REAL1 ", () -> "REAL2"));
        assertEquals("REAL1", first(() -> "REAL1", () -> "REAL2"));
    }

    @Test
    public void aSourceThatThrowsIsSkipped() {
        assertEquals("REAL2", first(() -> {
            throw new SecurityException("not allowed");
        }, () -> "REAL2"));
    }

    @Test
    public void noSerialIsNull() {
        assertNull(first(() -> "UNKNOWN", () -> "  "));
        assertNull(DeviceSerial.firstUsable(Collections.emptyList()));
    }
}
