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
package com.hmdm.launcher.impressbox.install;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class InstallWatchTest {

    private final List<String> calls = new ArrayList<>();
    private final InstallWatch<String> watch = new InstallWatch<>();

    private void listen(String receiver) {
        watch.listen(() -> {
            calls.add("register " + receiver);
            return receiver;
        });
    }

    private void stopIfIdle() {
        watch.stopIfIdle(receiver -> calls.add("unregister " + receiver));
    }

    @Test
    public void overlappingUpdateKeepsTheReceiverOfTheRunningInstall() {
        listen("first");
        watch.pending().put("com.a", new File("a.apk"));
        listen("second");
        stopIfIdle(); // the other flow ends, or its wait times out
        assertEquals(Collections.singletonList("register first"), calls);

        watch.pending().remove("com.a");
        stopIfIdle();
        stopIfIdle();
        assertEquals(Arrays.asList("register first", "unregister first"), calls);

        listen("third");
        assertEquals("register third", calls.get(2));
    }

    @Test
    public void installThatFinishedUnheardIsTakenOnce() {
        watch.pending().put("com.done", new File("done.apk"));
        watch.pending().put("com.running", new File("running.apk"));

        Map<String, File> finished = InstallWatch.takeFinished(watch.pending(),
                () -> Collections.singletonList("com.running"));
        assertEquals(Collections.singleton("com.done"), finished.keySet());
        assertEquals(Collections.singleton("com.running"), watch.pending().keySet());

        assertTrue(InstallWatch.takeFinished(watch.pending(),
                () -> Collections.singletonList("com.running")).isEmpty());
    }

    @Test
    public void installStillBeingHandedToTheInstallerIsNotTaken() {
        watch.pending().put("com.a", new File("a.apk"));
        InstallWatch.handOver("com.a", () -> assertTrue(
                InstallWatch.takeFinished(watch.pending(), Collections::emptyList).isEmpty()));
        assertEquals(1, watch.pending().size());
        assertEquals(1, InstallWatch.takeFinished(watch.pending(), Collections::emptyList).size());
    }
}
