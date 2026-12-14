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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class DocumentSinkTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> docs = new ArrayList<>();
    private final List<String> logged = new ArrayList<>();
    private final List<String> debug = new ArrayList<>();
    private boolean docsFail;

    private final DocumentSink sink = new DocumentSink(new DocumentSink.Documents() {
        @Override
        public void event(String type, String severity, String message, Map<String, Object> payload) {
            if (docsFail) {
                throw new IllegalStateException("queue broke");
            }
            docs.add(type + "/" + severity);
        }
    }, new DocumentSink.Lines() {
        @Override
        public void debug(String line) {
            debug.add(line);
        }

        @Override
        public void log(int level, String line) {
            logged.add(level + " " + line);
        }
    });

    private CommandRequest req() {
        return new CommandRequest("id-1", "reboot", mapper.createObjectNode(), "user:1", CallerType.PUSH);
    }

    @Test
    public void startedIsADocumentOnly() {
        sink.emit(CommandEvents.started(req()));
        assertEquals(1, docs.size());
        assertEquals("launcher.cmd.started/info", docs.get(0));
        assertTrue(logged.isEmpty());
    }

    @Test
    public void aResultIsADocumentAndExactlyOneLine() {
        sink.emit(CommandEvents.result(req(), CommandResult.ok("x"), 3));
        assertEquals(1, docs.size());
        assertEquals("launcher.cmd.result/info", docs.get(0));
        assertEquals(1, logged.size());
        assertTrue(logged.get(0), logged.get(0).startsWith(EventSink.INFO + " IBCMD result {"));
    }

    @Test
    public void aRefusalResultIsLoggedAsWarn() {
        sink.emit(CommandEvents.result(req(), CommandResult.of(CommandCode.REFUSED, "no"), 3));
        assertTrue(logged.get(0).startsWith(EventSink.WARN + " IBCMD result {"));
    }

    @Test
    public void aDebugEventStaysInLogcat() {
        sink.emit(CommandEvents.result(req(), CommandResult.ok("x"), 3).withLevel(EventSink.DEBUG));
        assertTrue(docs.isEmpty());
        assertTrue(logged.isEmpty());
        assertEquals(1, debug.size());
    }

    @Test
    public void aBrokenQueueStillLeavesTheDevicelogLineAndDoesNotThrow() {
        docsFail = true;
        sink.emit(CommandEvents.result(req(), CommandResult.ok("x"), 3));
        assertEquals(1, logged.size());
        assertTrue(docs.isEmpty());
    }

    @Test
    public void aRejectedEnvelopeIsADocumentAndALine() {
        sink.emit(CommandEvents.rejected("ibc1.lab-1.x.y", "lab-1", 2, 0));
        assertEquals("launcher.cmd.rejected/warn", docs.get(0));
        assertEquals(1, logged.size());
    }
}
