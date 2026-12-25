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

import com.hmdm.launcher.impressbox.command.StateFiles;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * What the fence keeps on disk: the machine's {@link FenceMachine.Persisted} part and the "provisioned" flag (the
 * kiosk has been locked once). One small text file of {@code key=value} lines, swapped in atomically. A missing or
 * damaged file reads as "nothing": not provisioned, no rules recorded. Pure Java (the file is given).
 */
public final class FenceStore {

    private final File file;

    public FenceStore(File file) {
        this.file = file;
    }

    private Map<String, String> read() {
        Map<String, String> m = new HashMap<>();
        String text = StateFiles.read(file);
        if (text == null) {
            return m;
        }
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                m.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        }
        return m;
    }

    private static long num(Map<String, String> m, String key, long dflt) {
        try {
            return Long.parseLong(m.get(key));
        } catch (RuntimeException e) {
            return dflt;
        }
    }

    private static String text(Map<String, String> m, String key) {
        String v = m.get(key);
        return v == null || v.isEmpty() ? null : v;
    }

    public boolean provisioned() {
        return "1".equals(read().get("provisioned"));
    }

    /** Sets the flag; once set it is never cleared by the launcher. */
    public synchronized void markProvisioned() {
        Map<String, String> m = read();
        if (!"1".equals(m.get("provisioned"))) {
            m.put("provisioned", "1");
            write(m);
        }
    }

    public FenceMachine.Persisted load() {
        Map<String, String> m = read();
        return new FenceMachine.Persisted((int) num(m, "hardFailureBoots", 0), num(m, "hardCountedBoot", Long.MIN_VALUE),
                "1".equals(m.get("rulesApplied")), text(m, "fingerprint"), num(m, "appliedBoot", Long.MIN_VALUE),
                text(m, "config"));
    }

    public synchronized void save(FenceMachine.Persisted p) {
        Map<String, String> m = read();
        m.put("hardFailureBoots", Integer.toString(p.hardFailureBoots));
        m.put("hardCountedBoot", Long.toString(p.hardCountedBoot));
        m.put("rulesApplied", p.rulesApplied ? "1" : "0");
        m.put("fingerprint", p.fingerprint == null ? "" : p.fingerprint);
        m.put("appliedBoot", Long.toString(p.appliedBoot));
        m.put("config", p.config == null ? "" : p.config);
        write(m);
    }

    private void write(Map<String, String> m) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : new java.util.TreeMap<>(m).entrySet()) {
            b.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        StateFiles.writeAtomic(file, b.toString());
    }
}
