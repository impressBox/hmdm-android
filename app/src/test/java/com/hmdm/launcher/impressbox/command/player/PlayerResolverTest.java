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
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlayerResolverTest {

    @Test
    public void configuredMainAppWins() {
        assertEquals("com.example.player", PlayerResolver.resolve(" com.example.player ", "com.hmdm.launcher"));
    }

    @Test
    public void emptyOrLauncherFallsBackToImpressPlayer() {
        assertEquals("com.impressplayer", PlayerResolver.resolve(null, "com.hmdm.launcher"));
        assertEquals("com.impressplayer", PlayerResolver.resolve("  ", "com.hmdm.launcher"));
        assertEquals("com.impressplayer", PlayerResolver.resolve("com.hmdm.launcher", "com.hmdm.launcher"));
    }
}
