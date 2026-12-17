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
package com.hmdm.launcher.impressbox.adb.fence;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ProvisionedLatchTest {

    @Test
    public void onlyOneCallerQueuesTheWrite() {
        ProvisionedLatch l = new ProvisionedLatch();
        assertTrue(l.tryQueue());
        assertFalse(l.tryQueue());
        assertFalse(l.tryQueue());
    }

    @Test
    public void aDroppedWriteIsQueuedAgainAfterRearm() {
        ProvisionedLatch l = new ProvisionedLatch();
        assertTrue(l.tryQueue());
        // the worker was replaced and the queued write never ran
        l.rearm();
        assertTrue(l.tryQueue());
        assertFalse(l.tryQueue());
    }

    @Test
    public void onceTheWriteRanNothingIsQueuedAgain() {
        ProvisionedLatch l = new ProvisionedLatch();
        assertTrue(l.tryQueue());
        l.done();
        assertTrue(l.isDone());
        l.rearm();
        assertFalse(l.tryQueue());
    }

    @Test
    public void aRefusedQueueCanBeRetried() {
        ProvisionedLatch l = new ProvisionedLatch();
        assertTrue(l.tryQueue());
        l.rearm();
        assertTrue(l.tryQueue());
    }
}
