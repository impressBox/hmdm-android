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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class FenceWorkerTest {

    @Test
    public void runsOnItsOwnThread() throws Exception {
        FenceWorker w = new FenceWorker("test-fence", 1000, System::currentTimeMillis);
        final String[] name = new String[1];
        Future<?> f = w.submit(() -> name[0] = Thread.currentThread().getName());
        assertNotNull(f);
        f.get(5, TimeUnit.SECONDS);
        assertEquals("test-fence", name[0]);
        assertFalse(w.running());
    }

    @Test
    public void aTaskThatRunsTooLongIsStuckAndTheNextOneGetsANewThread() throws Exception {
        final AtomicLong clock = new AtomicLong(0);
        FenceWorker w = new FenceWorker("test-fence-stuck", 1000, clock::get);
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch never = new CountDownLatch(1);
        final AtomicInteger interrupted = new AtomicInteger();
        w.submit(() -> {
            started.countDown();
            try {
                never.await();
            } catch (InterruptedException e) {
                interrupted.incrementAndGet();
            }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        // not yet: the task has run for no time
        assertFalse(w.stuck());
        assertFalse(w.unstick());
        clock.set(999);
        assertFalse(w.stuck());
        clock.set(1001);
        assertTrue(w.stuck());
        assertTrue(w.unstick());
        assertFalse(w.unstick());
        // a task queued after that runs although the first one never finished on its own
        final CountDownLatch ran = new CountDownLatch(1);
        w.submit(ran::countDown);
        assertTrue(ran.await(5, TimeUnit.SECONDS));
        // the stuck one was interrupted
        for (int i = 0; i < 50 && interrupted.get() == 0; i++) {
            Thread.sleep(20);
        }
        assertEquals(1, interrupted.get());
    }

    @Test
    public void aFinishedTaskIsNeverStuck() throws Exception {
        final AtomicLong clock = new AtomicLong(0);
        FenceWorker w = new FenceWorker("test-fence-done", 1000, clock::get);
        w.submit(() -> clock.addAndGet(5000)).get(5, TimeUnit.SECONDS);
        assertFalse(w.running());
        assertFalse(w.stuck());
        assertFalse(w.unstick());
    }
}
