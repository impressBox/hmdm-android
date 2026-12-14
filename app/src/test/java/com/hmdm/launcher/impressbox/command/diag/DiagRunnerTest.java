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

package com.hmdm.launcher.impressbox.command.diag;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

public class DiagRunnerTest {

    static final class Fake implements DiagSource {
        int sdk = 33;
        boolean readLogs = true;
        boolean dump = true;
        String statusText = "status\n";
        RuntimeException statusError;
        RuntimeException logcatAllError;
        String own = lines(300);
        String all = lines(300);

        static String lines(int n) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                sb.append("line ").append(i).append('\n');
            }
            return sb.toString();
        }

        @Override
        public int sdk() {
            return sdk;
        }

        @Override
        public boolean holds(String p) {
            return READ_LOGS.equals(p) ? readLogs : DUMP.equals(p) && dump;
        }

        @Override
        public String status() {
            if (statusError != null) {
                throw statusError;
            }
            return statusText;
        }

        @Override
        public String packages() {
            return "packages\n";
        }

        @Override
        public String storage() {
            return "storage\n";
        }

        @Override
        public String network() {
            return "network\n";
        }

        @Override
        public String permissions() {
            return "permissions\n";
        }

        @Override
        public String logcatOwn(DiagPlan plan) {
            return own;
        }

        @Override
        public String logcatAll(DiagPlan plan) {
            if (logcatAllError != null) {
                throw logcatAllError;
            }
            return all;
        }

        @Override
        public String exitReasons() {
            return "exit\n";
        }
    }

    private static DiagSection section(DiagOutput o, String name) {
        for (DiagSection s : o.sections) {
            if (s.name.equals(name)) {
                return s;
            }
        }
        throw new AssertionError("no section " + name);
    }

    private static final DiagPlan ALL = new DiagPlan(DiagPlan.ALL, 100, 0);

    @Test
    public void everythingHeldGivesEverything() {
        DiagOutput o = DiagRunner.run(ALL, new Fake(), DiagLimits.MAX_TOTAL_BYTES);
        assertEquals(8, o.sentCount());
        assertTrue(o.missingPermissions.isEmpty());
        assertEquals(DiagPlan.ALL.size(), o.sections.size());
    }

    @Test
    public void logcatIsCutToTheLineCount() {
        DiagOutput o = DiagRunner.run(ALL, new Fake(), DiagLimits.MAX_TOTAL_BYTES);
        String t = section(o, "logcatOwn").text;
        assertTrue(t, t.startsWith("line 200\n"));
        assertEquals(100, t.split("\n").length);
    }

    @Test
    public void logcatSecretsAreMasked() {
        Fake f = new Fake();
        f.own = "I/X: password=abc123 and token: zzz999\n";
        DiagOutput o = DiagRunner.run(new DiagPlan(Arrays.asList("logcatOwn"), 100, 0), f, 1000);
        String t = section(o, "logcatOwn").text;
        assertFalse(t, t.contains("abc123"));
        assertFalse(t, t.contains("zzz999"));
        assertTrue(t, t.contains("password=***"));
    }

    @Test
    public void withoutReadLogsAndDumpTheOthersStillComeAndTheMissingAreListed() {
        Fake f = new Fake();
        f.readLogs = false;
        f.dump = false;
        DiagOutput o = DiagRunner.run(ALL, f, DiagLimits.MAX_TOTAL_BYTES);
        assertEquals(6, o.sentCount());
        assertEquals("NEEDS_PRIVILEGE", section(o, "logcatAll").code);
        assertEquals("READ_LOGS", section(o, "logcatAll").reason);
        assertEquals("NEEDS_PRIVILEGE", section(o, "exitReasons").code);
        assertEquals(Arrays.asList("READ_LOGS", "DUMP"), o.missingPermissions);
        assertTrue(section(o, "logcatOwn").sent());
        assertFalse(o.texts().containsKey("logcatAll"));
    }

    @Test
    public void exitReasonsNeedAndroid11WhateverThePermission() {
        Fake f = new Fake();
        f.sdk = 29;
        f.dump = false;
        DiagOutput o = DiagRunner.run(ALL, f, DiagLimits.MAX_TOTAL_BYTES);
        assertEquals("UNSUPPORTED", section(o, "exitReasons").code);
        assertFalse(o.missingPermissions.contains("DUMP"));
    }

    @Test
    public void aFailingSectionDoesNotStopTheOthers() {
        Fake f = new Fake();
        f.statusError = new IllegalStateException("boom");
        DiagOutput o = DiagRunner.run(ALL, f, DiagLimits.MAX_TOTAL_BYTES);
        assertEquals("FAILED", section(o, "status").code);
        assertTrue(section(o, "status").reason.contains("boom"));
        assertEquals(7, o.sentCount());
    }

    @Test
    public void aSecurityExceptionIsNeedsPrivilege() {
        Fake f = new Fake();
        f.logcatAllError = new SecurityException("denied");
        DiagOutput o = DiagRunner.run(ALL, f, DiagLimits.MAX_TOTAL_BYTES);
        assertEquals("NEEDS_PRIVILEGE", section(o, "logcatAll").code);
    }

    @Test
    public void theTotalCapCutsTheLogsFirst() {
        DiagOutput o = DiagRunner.run(ALL, new Fake(), 500);
        assertTrue(DiagLimits.total(o.sections) <= 500);
        assertTrue(o.truncated().contains("logcatAll"));
        assertEquals("status\n", section(o, "status").text);
    }

    @Test
    public void resultDataHasOneEntryPerSection() {
        Fake f = new Fake();
        f.readLogs = false;
        DiagOutput o = DiagRunner.run(new DiagPlan(Arrays.asList("status", "logcatAll", "network"), 100, 0), f, 1000);
        Map<String, int[]> counts = new HashMap<>();
        counts.put("status", new int[]{1, 7});
        ObjectNode d = o.resultData("cmd-1", counts);
        assertEquals("cmd-1", d.get("diagId").asText());
        assertEquals("OK", d.get("sections").get("status").get("code").asText());
        assertEquals(1, d.get("sections").get("status").get("chunks").asInt());
        assertEquals(7, d.get("sections").get("status").get("bytes").asInt());
        assertEquals("NEEDS_PRIVILEGE", d.get("sections").get("logcatAll").get("code").asText());
        assertEquals("READ_LOGS", d.get("sections").get("logcatAll").get("reason").asText());
        // network has text but was not queued
        assertEquals("FAILED", d.get("sections").get("network").get("code").asText());
        assertEquals("READ_LOGS", d.get("missingPermissions").get(0).asText());
        assertTrue(d.toString().length() < 16384);
    }
}
