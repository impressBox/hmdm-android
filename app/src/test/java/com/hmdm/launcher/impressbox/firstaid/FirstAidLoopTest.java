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
package com.hmdm.launcher.impressbox.firstaid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.LauncherTicker;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/**
 * First aid runs from the launcher ticker alone: nothing here creates a log uploader, which is the situation of a build
 * with no log address or with elk_enabled off.
 */
public class FirstAidLoopTest {

    private static final String PLAYER = "com.impressplayer";

    private static final class Fake implements FirstAidLoop.Environment, FirstAidLoop.Sink, ActionStore {
        final FirstAidMode mode;
        long mono = 1_000_000;
        long wall = 1_800_000_000_000L;
        final List<FirstAidDecision> reported = Collections.synchronizedList(new ArrayList<FirstAidDecision>());
        final List<FirstAidDecision> acted = Collections.synchronizedList(new ArrayList<FirstAidDecision>());
        final List<Long> saved = new ArrayList<>();
        int observed;

        Fake(FirstAidMode mode) {
            this.mode = mode;
        }

        @Override
        public synchronized FirstAidConfig config() {
            return new FirstAidConfig(mode, 60_000, 300_000, true, new HashSet<>(Arrays.asList("x.y")));
        }

        @Override
        public synchronized FirstAidObservation observe() {
            observed++;
            mono += 20_000; // every tick stands for 20 s, the player is gone all the time
            wall += 20_000;
            return new FirstAidObservation(mono, wall, PLAYER, FirstAidObservation.Process.GONE, false, null, null);
        }

        FirstAidSnapshot snap = FirstAidSnapshot.unrestricted();

        @Override
        public synchronized FirstAidSnapshot snapshot() {
            return snap;
        }

        @Override
        public void report(FirstAidDecision d, String playerPackage) {
            reported.add(d);
        }

        @Override
        public void act(FirstAidDecision d) {
            acted.add(d);
        }

        @Override
        public long[] load() {
            long[] a = new long[saved.size()];
            for (int i = 0; i < a.length; i++) {
                a[i] = saved.get(i);
            }
            return a;
        }

        @Override
        public void append(long wallMs) {
            saved.add(wallMs);
        }
    }

    private static void tickMany(Fake f, FirstAidLoop loop, int n) {
        for (int i = 0; i < n; i++) {
            loop.tick();
        }
    }

    @Test
    public void actModeStartsThePlayerWithNoLogPipeline() {
        Fake f = new Fake(FirstAidMode.ACT);
        FirstAidLoop loop = new FirstAidLoop(new FirstAidRules(f), f, f);
        tickMany(f, loop, 6);
        assertEquals("act", loop.mode());
        assertEquals(1, f.acted.size());
        assertEquals(FirstAidDecision.Action.START, f.acted.get(0).action);
        assertTrue(f.reported.contains(f.acted.get(0)));
    }

    @Test
    public void observeModeReportsWhatItWouldDoAndDoesNotAct() {
        Fake f = new Fake(FirstAidMode.OBSERVE);
        FirstAidLoop loop = new FirstAidLoop(new FirstAidRules(f), f, f);
        tickMany(f, loop, 6);
        assertTrue(f.acted.isEmpty());
        assertTrue(f.reported.size() >= 1);
        assertEquals(FirstAidDecision.Kind.WOULD_ACT, f.reported.get(0).kind);
    }

    @Test
    public void offModeDoesNotEvenLookAtThePlayer() {
        Fake f = new Fake(FirstAidMode.OFF);
        FirstAidLoop loop = new FirstAidLoop(new FirstAidRules(f), f, f);
        tickMany(f, loop, 10);
        assertEquals(0, f.observed);
        assertTrue(f.reported.isEmpty() && f.acted.isEmpty());
        assertEquals("off", loop.mode());
    }

    @Test
    public void theTickerDrivesItWithoutAnUploader() throws Exception {
        Fake f = new Fake(FirstAidMode.ACT);
        final FirstAidLoop loop = new FirstAidLoop(new FirstAidRules(f), f, f);
        LauncherTicker ticker = new LauncherTicker();
        Runnable tick = new Runnable() {
            @Override
            public void run() {
                loop.tick();
            }
        };
        ticker.register("first-aid", 0, 20, tick);
        ticker.start();
        ticker.start();
        Thread.sleep(300);
        ticker.stop();
        assertTrue(f.acted.size() >= 1);
        assertEquals(FirstAidDecision.Action.START, f.acted.get(0).action);
    }

    @Test
    public void aPauseReachesTheReportAndNeverTheAction() {
        Fake f = new Fake(FirstAidMode.ACT);
        f.snap = new FirstAidSnapshot(true, true, false, true, null, true, false); // an ADB session is open
        FirstAidLoop loop = new FirstAidLoop(new FirstAidRules(f), f, f);
        tickMany(f, loop, 30);
        assertTrue(f.acted.isEmpty());
        assertEquals(1, f.reported.size());
        assertEquals(FirstAidDecision.Kind.PAUSED, f.reported.get(0).kind);
        assertEquals("adbSession", f.reported.get(0).reason);
    }
}
