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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RestartMethodChooserTest {

    @Test
    public void autoWithoutShellIsHide() {
        assertEquals(RestartMethod.HIDE, RestartMethodChooser.choose(RestartMethod.AUTO, false).method);
    }

    @Test
    public void autoWithShellIsForceStop() {
        assertEquals(RestartMethod.FORCE_STOP, RestartMethodChooser.choose(RestartMethod.AUTO, true).method);
    }

    @Test
    public void forceStopWithoutShellNeedsPrivilege() {
        RestartMethodChooser.Choice c = RestartMethodChooser.choose(RestartMethod.FORCE_STOP, false);
        assertNull(c.method);
        assertTrue(c.needsPrivilege);
        assertTrue(c.message.contains("L2"));
    }

    @Test
    public void explicitL0MethodsAreKept() {
        assertEquals(RestartMethod.HIDE, RestartMethodChooser.choose(RestartMethod.HIDE, true).method);
        assertEquals(RestartMethod.KILL_BACKGROUND,
                RestartMethodChooser.choose(RestartMethod.KILL_BACKGROUND, false).method);
    }

    @Test
    public void unknownMethodIsABadArgument() {
        RestartMethodChooser.Choice c = RestartMethodChooser.choose(RestartMethod.parse("nuke"), true);
        assertNull(c.method);
        assertFalse(c.needsPrivilege);
    }

    @Test
    public void parseDefaultsToAuto() {
        assertEquals(RestartMethod.AUTO, RestartMethod.parse(null));
        assertEquals(RestartMethod.KILL_BACKGROUND, RestartMethod.parse("killBackground"));
        assertEquals(RestartMethod.FORCE_STOP, RestartMethod.parse("forceStop"));
    }
}
