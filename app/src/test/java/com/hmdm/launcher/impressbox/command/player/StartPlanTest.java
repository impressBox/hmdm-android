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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StartPlanTest {

    private static StartPlan plan(boolean installed, boolean enabled, boolean hidden, boolean healthy, boolean fg) {
        return StartPlan.of(new PlayerState(installed, enabled, hidden, healthy, fg));
    }

    @Test
    public void missingPackageFailsAndNeverInstalls() {
        assertEquals(StartPlan.Action.FAIL_NOT_INSTALLED, plan(false, false, false, false, false).action);
    }

    @Test
    public void disabledPackageFails() {
        assertEquals(StartPlan.Action.FAIL_DISABLED, plan(true, false, false, false, false).action);
    }

    @Test
    public void hiddenPackageIsUnhiddenThenLaunched() {
        StartPlan p = plan(false, true, true, false, false);
        assertEquals(StartPlan.Action.LAUNCH, p.action);
        assertTrue(p.unhideFirst);
    }

    @Test
    public void healthyAndInFrontIsLeftAlone() {
        assertEquals(StartPlan.Action.ALREADY_RUNNING, plan(true, true, false, true, true).action);
    }

    @Test
    public void healthyButNotInFrontIsLaunched() {
        StartPlan p = plan(true, true, false, true, false);
        assertEquals(StartPlan.Action.LAUNCH, p.action);
        assertFalse(p.unhideFirst);
    }

    @Test
    public void stoppedPlayerIsLaunched() {
        assertEquals(StartPlan.Action.LAUNCH, plan(true, true, false, false, false).action);
    }
}
