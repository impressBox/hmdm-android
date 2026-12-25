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

public class PlayerStartLogTest {

    @Test
    public void noStartMeansNoWait() {
        assertEquals(0, new PlayerStartLog().restartWaitSeconds(1000));
    }

    @Test
    public void restartWaitsOutTheInterval() {
        PlayerStartLog l = new PlayerStartLog();
        l.started(1000);
        assertEquals(120, l.restartWaitSeconds(1000));
        assertEquals(20, l.restartWaitSeconds(1100));
        assertEquals(0, l.restartWaitSeconds(1120));
        assertEquals(0, l.restartWaitSeconds(5000));
    }
}
