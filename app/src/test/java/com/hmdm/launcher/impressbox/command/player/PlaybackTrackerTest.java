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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

public class PlaybackTrackerTest {

    @Test
    public void countsFromFirstUpSample() {
        PlaybackTracker t = new PlaybackTracker();
        assertEquals(0, t.playbackMs(5000));
        t.sample(1000, true);
        t.sample(2000, true);
        assertEquals(4000, t.playbackMs(5000));
    }

    @Test
    public void aBreakStartsOver() {
        PlaybackTracker t = new PlaybackTracker();
        t.sample(1000, true);
        t.sample(2000, false);
        assertEquals(0, t.playbackMs(3000));
        t.sample(4000, true);
        assertEquals(1000, t.playbackMs(5000));
    }

    @Test
    public void runningFollowsTheSamples() {
        PlaybackTracker t = new PlaybackTracker();
        assertFalse(t.running());
        t.sample(1000, true);
        assertTrue(t.running());
        assertEquals(0, t.playbackMs(1000));
        t.sample(2000, false);
        assertFalse(t.running());
    }
}
