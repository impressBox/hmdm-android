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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Commands that are "started, awaiting the effect" (a reboot, a player restart). They are on disk, so the result is
 * still sent after the process died or the device rebooted. {@link #resolve} is called at every launcher start (and may
 * be called again later); it returns the results that are due and removes those records.
 */
public final class PendingStore {

    public static final String AWAIT_REBOOT = "reboot";
    public static final int MAX_RECORDS = 20;
    /** A record that nobody finished is dropped this long after its deadline. */
    static final long KEEP_AFTER_DEADLINE_SECONDS = 86400;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static final class Record {
        public final String id;
        public final String cmd;
        public final String actor;
        public final String awaiting;
        public final long anchor;
        public final long startedSeconds;
        public final long deadlineSeconds;
        /** Launcher-owned boot marker taken before the reboot (-1 / 0 when none): uptime and wall clock in ms. */
        public final long markerElapsedMs;
        public final long markerWallMs;
        /** Who asked, as in the events: push | localApi. */
        public final String via;

        public Record(String id, String cmd, String actor, String awaiting, long anchor, long startedSeconds,
                      long deadlineSeconds) {
            this(id, cmd, actor, awaiting, anchor, startedSeconds, deadlineSeconds, -1, 0);
        }

        public Record(String id, String cmd, String actor, String awaiting, long anchor, long startedSeconds,
                      long deadlineSeconds, long markerElapsedMs, long markerWallMs) {
            this(id, cmd, actor, awaiting, anchor, startedSeconds, deadlineSeconds, markerElapsedMs, markerWallMs,
                    CallerType.PUSH.label);
        }

        public Record(String id, String cmd, String actor, String awaiting, long anchor, long startedSeconds,
                      long deadlineSeconds, long markerElapsedMs, long markerWallMs, String via) {
            this.via = via == null || via.isEmpty() ? CallerType.PUSH.label : via;
            this.markerElapsedMs = markerElapsedMs;
            this.markerWallMs = markerWallMs;
            this.id = id;
            this.cmd = cmd;
            this.actor = actor;
            this.awaiting = awaiting;
            this.anchor = anchor;
            this.startedSeconds = startedSeconds;
            this.deadlineSeconds = deadlineSeconds;
        }
    }

    /** A result that is due for a record. */
    public static final class Due {
        public final Record record;
        public final CommandResult result;

        Due(Record record, CommandResult result) {
            this.record = record;
            this.result = result;
        }
    }

    /**
     * Says that another component still owns a record's result, so the generic resolver must leave it alone (the network
     * guard owns its commands while its own record exists).
     */
    public interface Hold {
        boolean holds(Record r);
    }

    private final File file;
    private final List<Record> records = new ArrayList<>();
    private volatile Hold hold;

    public PendingStore(File file) {
        this.file = file;
        String text = StateFiles.read(file);
        if (text == null) {
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(text);
            JsonNode items = root == null ? null : root.get("items");
            if (items == null || !items.isArray()) {
                return;
            }
            for (JsonNode n : items) {
                Record r = parse(n);
                if (r != null) {
                    records.add(r);
                }
            }
        } catch (Exception e) {
            records.clear(); // damaged file: nothing pending
        }
    }

    /** Records for which {@code hold} answers true are skipped by {@link #resolve} (kept as they are). */
    public void setHold(Hold hold) {
        this.hold = hold;
    }

    /** False when the record could not be written (the executor then does not start the command). */
    public synchronized boolean put(Record r) {
        List<Record> before = new ArrayList<>(records);
        removeId(r.id);
        records.add(r);
        while (records.size() > MAX_RECORDS) {
            records.remove(0);
        }
        if (!save()) {
            records.clear();
            records.addAll(before);
            return false;
        }
        return true;
    }

    public synchronized void remove(String id) {
        if (removeId(id)) {
            save();
        }
    }

    public synchronized List<Record> all() {
        return new ArrayList<>(records);
    }

    /**
     * @param bootCountNow Settings.Global.BOOT_COUNT now, -1 when unknown
     * @return the results that are due; their records are removed
     */
    public synchronized List<Due> resolve(long bootCountNow, long nowSeconds) {
        return resolve(BootSnapshot.countOnly(bootCountNow), nowSeconds);
    }

    /** As above, with the boot state now; a record with a marker is also confirmed without BOOT_COUNT. */
    public synchronized List<Due> resolve(BootSnapshot now, long nowSeconds) {
        return resolve(now, nowSeconds, null);
    }

    /** As {@link #resolve(BootSnapshot, long)} for the records waiting for {@code awaiting} only (the scheduled deadline check). */
    public synchronized List<Due> resolve(BootSnapshot now, long nowSeconds, String awaiting) {
        List<Due> due = new ArrayList<>();
        for (Iterator<Record> it = records.iterator(); it.hasNext(); ) {
            Record r = it.next();
            Hold h = hold;
            if ((awaiting != null && !awaiting.equals(r.awaiting)) || (h != null && h.holds(r))) {
                continue;
            }
            CommandResult result = decide(r, now, nowSeconds);
            if (result != null) {
                due.add(new Due(r, result));
                it.remove();
            } else if (nowSeconds > r.deadlineSeconds + KEEP_AFTER_DEADLINE_SECONDS) {
                it.remove();
            }
        }
        if (!due.isEmpty()) {
            save();
        }
        return due;
    }

    /** True when a reboot record is still inside its deadline; a record past it no longer blocks a new reboot. */
    public static boolean hasLiveReboot(List<Record> records, long nowSeconds) {
        for (Record r : records) {
            if (AWAIT_REBOOT.equals(r.awaiting) && nowSeconds <= r.deadlineSeconds) {
                return true;
            }
        }
        return false;
    }

    static CommandResult decide(Record r, BootSnapshot now, long nowSeconds) {
        if (AWAIT_REBOOT.equals(r.awaiting)) {
            String by = BootSnapshot.confirmedBy(r.anchor, r.markerElapsedMs, r.markerWallMs, now);
            if (by != null) {
                ObjectNode d = CommandResult.newData();
                putBootCount(d, "bootCount", now.bootCount);
                putBootCount(d, "previousBootCount", r.anchor);
                d.put("confirmedBy", by);
                d.put("secondsSinceStart", Math.max(0, nowSeconds - r.startedSeconds));
                if (now.bootReason != null && !now.bootReason.isEmpty()) {
                    d.put("bootReason", now.bootReason);
                } else {
                    d.putNull("bootReason");
                }
                // from the marker (just before the reboot call) to the start of the new boot; null if clocks disagree
                long down = r.markerWallMs > 0 && now.hasClock() ? (now.bootEpochMs() - r.markerWallMs) / 1000 : -1;
                if (down >= 0) {
                    d.put("downSeconds", down);
                } else {
                    d.putNull("downSeconds");
                }
                return new CommandResult(CommandCode.OK, "the device rebooted", d);
            }
            if (nowSeconds > r.deadlineSeconds) {
                ObjectNode d = CommandResult.newData();
                putBootCount(d, "bootCount", now.bootCount);
                d.put("waitedSeconds", Math.max(0, nowSeconds - r.startedSeconds));
                return new CommandResult(CommandCode.FAILED, "no new boot before the deadline", d);
            }
            return null;
        }
        if (nowSeconds > r.deadlineSeconds) {
            ObjectNode d = CommandResult.newData();
            d.put("awaiting", r.awaiting);
            return new CommandResult(CommandCode.FAILED, "the effect was not seen before the deadline", d);
        }
        return null;
    }

    private static void putBootCount(ObjectNode d, String name, long value) {
        if (value >= 0) {
            d.put(name, value);
        } else {
            d.putNull(name);
        }
    }

    private boolean removeId(String id) {
        boolean removed = false;
        for (Iterator<Record> it = records.iterator(); it.hasNext(); ) {
            if (it.next().id.equals(id)) {
                it.remove();
                removed = true;
            }
        }
        return removed;
    }

    private boolean save() {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("v", 1);
        ArrayNode items = root.putArray("items");
        for (Record r : records) {
            ObjectNode n = items.addObject();
            n.put("id", r.id);
            n.put("cmd", r.cmd);
            n.put("actor", r.actor);
            n.put("awaiting", r.awaiting);
            n.put("anchor", r.anchor);
            n.put("started", r.startedSeconds);
            n.put("deadline", r.deadlineSeconds);
            n.put("markerElapsed", r.markerElapsedMs);
            n.put("markerWall", r.markerWallMs);
            n.put("via", r.via);
        }
        return StateFiles.writeAtomic(file, root.toString());
    }

    private static Record parse(JsonNode n) {
        if (n == null || !n.isObject() || !n.path("id").isTextual() || !n.path("cmd").isTextual()
                || !n.path("awaiting").isTextual() || !n.path("deadline").isIntegralNumber()) {
            return null;
        }
        return new Record(n.get("id").asText(), n.get("cmd").asText(), n.path("actor").asText(""),
                n.get("awaiting").asText(), n.path("anchor").asLong(-1), n.path("started").asLong(0),
                n.get("deadline").asLong(), n.path("markerElapsed").asLong(-1), n.path("markerWall").asLong(0),
                n.path("via").asText(CallerType.PUSH.label));
    }
}
