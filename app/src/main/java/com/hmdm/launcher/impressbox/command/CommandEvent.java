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

import java.util.Map;

/**
 * One command event, ready for the events pipeline: the contract document (type, severity, message, payload as in
 * docs/launcher-events.json) and the single RemoteLogger line that goes with it for the HMDM devicelog.
 */
public final class CommandEvent {

    public static final String RECEIVED = "received";
    public static final String STARTED = "started";
    public static final String RESULT = "result";
    public static final String REJECTED = "rejected";

    /** received | started | result | rejected */
    public final String stage;
    /** EventSink.DEBUG (logcat only), INFO or WARN: how the line is logged and whether a document is written. */
    public final int level;
    /** launcher.cmd.received and so on. */
    public final String type;
    /** debug | info | warn | error, as in EventDocuments. */
    public final String severity;
    public final String message;
    /** Plain Java values (Map, List, String, Number, Boolean) in contract order; "v" is added by the builder. */
    public final Map<String, Object> payload;
    /** The devicelog line: {@code IBCMD <stage> {json}}. */
    public final String line;
    /** True when the line goes to RemoteLogger: result, a refusal that ends a command, a rejected envelope. */
    public final boolean logLine;

    CommandEvent(String stage, int level, String type, String severity, String message, Map<String, Object> payload,
                 String line, boolean logLine) {
        this.stage = stage;
        this.level = level;
        this.type = type;
        this.severity = severity;
        this.message = message;
        this.payload = payload;
        this.line = line;
        this.logLine = logLine;
    }

    /** The same event at another level (a read-only command that worked is only logcat). */
    public CommandEvent withLevel(int newLevel) {
        return new CommandEvent(stage, newLevel, type, severity, message, payload, line, logLine);
    }
}
