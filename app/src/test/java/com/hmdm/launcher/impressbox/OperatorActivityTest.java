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

package com.hmdm.launcher.impressbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.command.CallerType;
import com.hmdm.launcher.impressbox.firstaid.HealthPortFlag;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

/** Operator-command memory, the admin-screen counter and the persisted health-port flag. */
public class OperatorActivityTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void onlyPlayerAndShellCommandsFromAPersonCount() {
        assertTrue(OperatorActivity.counts("startPlayer", CallerType.PUSH));
        assertTrue(OperatorActivity.counts("restartPlayer", CallerType.LOCAL_API));
        assertTrue(OperatorActivity.counts("exec", CallerType.PUSH));
        assertFalse(OperatorActivity.counts("startPlayer", CallerType.FIRST_AID));
        assertFalse(OperatorActivity.counts("restartPlayer", CallerType.FIRST_AID));
        assertFalse(OperatorActivity.counts("reboot", CallerType.PUSH));
        assertFalse(OperatorActivity.counts("getStatus", CallerType.LOCAL_API));
        assertFalse(OperatorActivity.counts(null, CallerType.PUSH));
        assertFalse(OperatorActivity.counts("exec", null));
    }

    @Test
    public void theAgeCountsFromTheLastOperatorCommand() {
        OperatorActivity a = new OperatorActivity();
        assertNull(a.agoMs(5_000));
        a.note("getStatus", CallerType.PUSH);
        a.note("restartPlayer", CallerType.FIRST_AID);
        assertNull(a.agoMs());
        a.noteAt(1_000);
        assertEquals(Long.valueOf(4_000), a.agoMs(5_000));
        a.noteAt(9_000);
        assertEquals(Long.valueOf(1_000), a.agoMs(10_000));
        assertEquals(Long.valueOf(0), a.agoMs(8_000)); // never negative
    }

    @Test
    public void adminScreensCountOnlyNonMainActivitiesAndLetGo() {
        AdminScreens s = new AdminScreens();
        Object main = new Object();
        Object admin = new Object();
        s.resumed(main, false);
        assertFalse(s.inFront());
        s.resumed(admin, true);
        assertTrue(s.inFront());
        s.gone(main);
        assertTrue(s.inFront());
        s.gone(admin);
        assertFalse(s.inFront());
    }

    @Test
    public void theHealthFlagIsPerPackageAndVersionAndSurvivesARestart() {
        File f = new File(tmp.getRoot(), "firstaid/health-port-seen.txt");
        HealthPortFlag a = new HealthPortFlag(f);
        assertFalse(a.seen("com.p", 7));
        a.markSeen("com.p", 7);
        assertTrue(a.seen("com.p", 7));
        assertFalse(a.seen("com.p", 8)); // a new versionCode starts unarmed
        assertFalse(a.seen("com.q", 7));
        HealthPortFlag b = new HealthPortFlag(f); // a new process
        assertTrue(b.seen("com.p", 7));
        b.markSeen("com.p", 8);
        assertFalse(b.seen("com.p", 7));
        assertTrue(new HealthPortFlag(f).seen("com.p", 8));
        assertFalse(new HealthPortFlag(new File(tmp.getRoot(), "none.txt")).seen("com.p", 1));
        assertFalse(a.seen(null, 1));
    }
}
