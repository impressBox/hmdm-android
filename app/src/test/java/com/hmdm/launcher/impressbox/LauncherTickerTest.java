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
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

public class LauncherTickerTest {

    private static Runnable counter(final AtomicInteger n) {
        return new Runnable() {
            @Override
            public void run() {
                n.incrementAndGet();
            }
        };
    }

    @Test
    public void startTwiceAndRegisterTwiceStillTicksOncePerPeriod() throws Exception {
        LauncherTicker ticker = new LauncherTicker();
        AtomicInteger n = new AtomicInteger();
        ticker.register("a", 0, 100, counter(n));
        ticker.register("a", 0, 100, counter(n)); // same name: ignored
        ticker.start();
        ticker.start();
        ticker.start();
        Thread.sleep(550);
        ticker.stop();
        int ticks = n.get(); // at 0, 100, ... 500 ms: 6 at most, a doubled schedule would give 10 or more
        assertTrue("ticks " + ticks, ticks >= 3 && ticks <= 7);
    }

    @Test
    public void taskRegisteredAfterStartRuns() throws Exception {
        LauncherTicker ticker = new LauncherTicker();
        ticker.start();
        AtomicInteger n = new AtomicInteger();
        ticker.register("late", 0, 100, counter(n));
        ticker.register("late", 0, 100, counter(n));
        Thread.sleep(350);
        ticker.stop();
        int ticks = n.get();
        assertTrue("ticks " + ticks, ticks >= 2 && ticks <= 5);
    }

    @Test
    public void aThrowingTaskDoesNotStopTheOthersOrItself() throws Exception {
        LauncherTicker ticker = new LauncherTicker();
        final AtomicInteger bad = new AtomicInteger();
        AtomicInteger good = new AtomicInteger();
        ticker.register("bad", 0, 50, new Runnable() {
            @Override
            public void run() {
                bad.incrementAndGet();
                throw new IllegalStateException("boom");
            }
        });
        ticker.register("good", 0, 50, counter(good));
        ticker.start();
        Thread.sleep(300);
        ticker.stop();
        assertTrue(bad.get() >= 3);
        assertTrue(good.get() >= 3);
        assertEquals(true, ticker.isStarted());
    }

    @Test
    public void anErrorDoesNotEndTheTaskAndIsReportedOncePerTaskAndClass() throws Exception {
        LauncherTicker ticker = new LauncherTicker();
        final java.util.List<String> reports = java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
        ticker.setErrorListener(new LauncherTicker.ErrorListener() {
            @Override
            public void onTaskError(String task, Throwable error) {
                reports.add(task + ":" + error.getClass().getSimpleName());
            }
        });
        final AtomicInteger runs = new AtomicInteger();
        ticker.register("odd", 0, 50, new Runnable() {
            @Override
            public void run() {
                int n = runs.incrementAndGet();
                if (n % 2 == 1) {
                    throw new NoSuchMethodError("vendor rom");
                }
                throw new IllegalStateException("x");
            }
        });
        ticker.register("other", 0, 50, new Runnable() {
            @Override
            public void run() {
                throw new NoSuchMethodError("again");
            }
        });
        ticker.start();
        Thread.sleep(400);
        ticker.stop();
        assertTrue("runs " + runs.get(), runs.get() >= 4); // an Error would have cancelled the task after the first run
        assertEquals(3, reports.size());
        assertTrue(reports.contains("odd:NoSuchMethodError"));
        assertTrue(reports.contains("odd:IllegalStateException"));
        assertTrue(reports.contains("other:NoSuchMethodError"));
    }
}
