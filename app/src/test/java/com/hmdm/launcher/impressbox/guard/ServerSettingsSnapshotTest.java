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
package com.hmdm.launcher.impressbox.guard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class ServerSettingsSnapshotTest {

    private static final String PKG = "com.hmdm.launcher";

    @Test
    public void returnsWhatTheServerSent() {
        ServerSettingsSnapshot s = new ServerSettingsSnapshot.Builder().add(PKG, "remote_shell", "off").build();
        assertEquals("off", s.get(PKG, "remote_shell"));
        assertNull(s.get(PKG, "adb_mode"));
        assertNull(s.get("other.app", "remote_shell"));
    }

    @Test
    public void laterBuilderChangesDoNotReachABuiltSnapshot() {
        ServerSettingsSnapshot.Builder b = new ServerSettingsSnapshot.Builder().add(PKG, "adb_mode", "off");
        ServerSettingsSnapshot s = b.build();
        b.add(PKG, "adb_mode", "keep").add(PKG, "remote_shell", "on");
        assertEquals("off", s.get(PKG, "adb_mode"));
        assertNull(s.get(PKG, "remote_shell"));
    }

    @Test
    public void emptyHasNothing() {
        assertEquals(0, ServerSettingsSnapshot.EMPTY.size());
        assertNull(ServerSettingsSnapshot.EMPTY.get(PKG, "x"));
    }
}
