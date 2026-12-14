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
package com.hmdm.launcher.impressbox.events;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ConfigTriggerTest {

    @Test
    public void screenRequestIsManualWhateverElse() {
        assertEquals("manual", ConfigTrigger.choose(true, 1000, 1500, true));
    }

    @Test
    public void syncRightAfterAPushIsPush() {
        assertEquals("push", ConfigTrigger.choose(false, 1_000_000, 1_000_000 + 5_000, false));
        assertEquals("push", ConfigTrigger.choose(false, 1_000_000, 1_000_000 + ConfigTrigger.PUSH_WINDOW_MS, true));
    }

    @Test
    public void oldOrMissingPushFallsBackToBootOrPeriodic() {
        assertEquals("periodic", ConfigTrigger.choose(false, 1_000_000, 1_000_000 + 300_000, false));
        assertEquals("boot", ConfigTrigger.choose(false, 0, 5, true));
        assertEquals("periodic", ConfigTrigger.choose(false, 0, 5, false));
        assertEquals("periodic", ConfigTrigger.choose(false, 2_000, 1_000, false)); // clock went back
    }
}
