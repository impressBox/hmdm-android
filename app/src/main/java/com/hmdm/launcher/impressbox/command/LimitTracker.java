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

package com.hmdm.launcher.impressbox.command;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Per command run counters of {@link CommandPolicy}, kept on disk so that a reboot does not reset them. Push, local
 * API and first aid share one tracker. Times are UTC seconds of the executor's clock; a time in the future (the clock
 * went back) counts as "now", so a clock jump cannot lock a command for longer than its window.
 */
public final class LimitTracker {

    private final File file;
    private final Map<String, List<Long>> runs = new HashMap<>();

    public LimitTracker(File file) {
        this.file = file;
        String text = StateFiles.read(file);
        if (text != null) {
            for (String line : text.split("\n")) {
                int tab = line.indexOf('\t');
                if (tab < 1) {
                    continue;
                }
                try {
                    long t = Long.parseLong(line.substring(tab + 1).trim());
                    String cmd = line.substring(0, tab);
                    if (CommandPolicy.get(cmd) != null) {
                        list(cmd).add(t);
                    }
                } catch (NumberFormatException e) {
                    // damaged line: ignored
                }
            }
        }
    }

    /**
     * Takes one run of the command if the limit allows it.
     *
     * @return 0 when taken (and written to disk); otherwise the seconds until the command may run again (at least 1)
     */
    public synchronized long tryAcquire(String cmd, long nowSeconds) {
        CommandPolicy.Entry e = CommandPolicy.get(cmd);
        if (e == null) {
            return 1;
        }
        List<Long> times = list(cmd);
        prune(times, e, nowSeconds);
        long wait = 0;
        if (times.size() >= e.max) {
            wait = times.get(times.size() - e.max) + e.perSeconds - nowSeconds;
        }
        if (e.minIntervalSeconds > 0 && !times.isEmpty()) {
            wait = Math.max(wait, times.get(times.size() - 1) + e.minIntervalSeconds - nowSeconds);
        }
        if (wait > 0) {
            return wait;
        }
        times.add(nowSeconds);
        if (!save()) {
            times.remove(times.size() - 1);
            return 60; // cannot count: refuse rather than run without a limit
        }
        return 0;
    }

    /** Gives back the run taken at {@code nowSeconds}: a refused command does not use a limit. */
    public synchronized void refund(String cmd, long nowSeconds) {
        List<Long> times = list(cmd);
        int i = times.lastIndexOf(nowSeconds);
        if (i >= 0) {
            times.remove(i);
            save();
        }
    }

    /** Runs of the command inside its window (for tests and status). */
    public synchronized int used(String cmd, long nowSeconds) {
        CommandPolicy.Entry e = CommandPolicy.get(cmd);
        if (e == null) {
            return 0;
        }
        List<Long> times = list(cmd);
        prune(times, e, nowSeconds);
        return times.size();
    }

    private List<Long> list(String cmd) {
        List<Long> l = runs.get(cmd);
        if (l == null) {
            l = new ArrayList<>();
            runs.put(cmd, l);
        }
        return l;
    }

    private static void prune(List<Long> times, CommandPolicy.Entry e, long now) {
        for (int i = 0; i < times.size(); i++) {
            if (times.get(i) > now) {
                times.set(i, now);
            }
        }
        java.util.Collections.sort(times);
        while (!times.isEmpty() && times.get(0) <= now - e.perSeconds) {
            times.remove(0);
        }
    }

    private boolean save() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<Long>> en : runs.entrySet()) {
            for (Long t : en.getValue()) {
                sb.append(en.getKey()).append('\t').append(t).append('\n');
            }
        }
        return StateFiles.writeAtomic(file, sb.toString());
    }
}
