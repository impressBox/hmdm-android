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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AppChangesTest {

    @Test
    public void absentPreviousVersionMeansInstalled() {
        assertEquals("installed", AppChanges.classify(null));
        assertEquals("installed", AppChanges.classify(""));
        assertEquals("updated", AppChanges.classify("2.1.20"));
        assertEquals("install", AppChanges.operation(null));
        assertEquals("update", AppChanges.operation("2.1.20"));
    }

    @Test
    public void attemptsCountPerPackageAndTargetAndSuccessStartsOver() {
        AppChanges.AttemptCounter c = new AppChanges.AttemptCounter();
        assertEquals(1, c.next("com.a", "2"));
        assertEquals(2, c.next("com.a", "2"));
        assertEquals(1, c.next("com.a", "3"));
        assertEquals(1, c.next("com.b", "2"));
        assertEquals(1, c.next("com.a", null));
        c.reset("com.a");
        assertEquals(1, c.next("com.a", "2"));
        assertEquals(2, c.next("com.b", "2"));
    }

    @Test
    public void resetDoesNotTouchPackagesWithTheSamePrefix() {
        AppChanges.AttemptCounter c = new AppChanges.AttemptCounter();
        c.next("com.a", "1");
        c.next("com.ab", "1");
        c.reset("com.a");
        assertEquals(2, c.next("com.ab", "1"));
    }

    @Test
    public void completionHeardByTwoReceiversIsReportedOnce() {
        AppChanges.Attempts<String> a = new AppChanges.Attempts<>();
        a.begin("com.a", "first");
        assertEquals("first", a.claim("com.a").attempt);
        assertNull(a.claim("com.a"));
        assertNull(a.take("com.a"));
        a.begin("com.a", "second");
        assertEquals("second", a.claim("com.a").attempt);
    }

    @Test
    public void unheardCompletionIsReportedOnceAndALateBroadcastIsNot() {
        AppChanges.Attempts<String> a = new AppChanges.Attempts<>();
        a.begin("com.a", "first");
        assertEquals("first", a.take("com.a"));
        assertNull(a.take("com.a"));
        assertNull(a.claim("com.a"));
    }

    @Test
    public void completionWithUnknownStartIsStillReportedOnce() {
        AppChanges.Attempts<String> a = new AppChanges.Attempts<>();
        assertNotNull(a.claim("com.a"));
        assertNull(a.claim("com.a"));
    }

    @Test
    public void unheardInstallSucceededOnlyWhenThePackageWasWritten() {
        assertTrue(AppChanges.changed(null, 5L));
        assertTrue(AppChanges.changed(4L, 5L));
        assertFalse(AppChanges.changed(5L, 5L));
        assertFalse(AppChanges.changed(5L, null));
        assertFalse(AppChanges.changed(null, null));
    }
}
