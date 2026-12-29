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
 * The sink of the command path: every event becomes a contract document (queued for the log server), and the events
 * that end a command also leave one RemoteLogger line for the HMDM devicelog. DEBUG events (a read-only command that
 * worked) stay in logcat. Never throws: an event must not break a command. Pure Java; the Android parts are the two
 * small interfaces.
 */
public final class DocumentSink implements EventSink {

    /** The events pipeline: EventDocuments builds the document, the queue keeps it. */
    public interface Documents {
        void event(String type, String severity, String message, Map<String, Object> payload);
    }

    /** logcat and RemoteLogger. */
    public interface Lines {
        void debug(String line);

        void log(int level, String line);
    }

    private final Documents documents;
    private final Lines lines;

    public DocumentSink(Documents documents, Lines lines) {
        this.documents = documents;
        this.lines = lines;
    }

    @Override
    public void emit(CommandEvent e) {
        try {
            if (e.level <= DEBUG) {
                lines.debug(e.line);
                return;
            }
            try {
                documents.event(e.type, e.severity, e.message, e.payload);
            } finally {
                if (e.logLine) {
                    lines.log(e.level, e.line);
                }
            }
        } catch (RuntimeException ignored) {
            // logging must never break the command
        }
    }
}
