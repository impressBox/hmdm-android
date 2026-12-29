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
package com.hmdm.launcher.impressbox.events;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Builds the log documents of docs/launcher-events.json (contract version 1): plain log lines and structured
 * events, field names and order as in the contract, "action.payload" a string that holds one JSON object, long
 * output split into chunks. Pure Java, no Android imports. Thread-safe.
 */
public final class EventDocuments {

    public static final int CONTRACT_VERSION = 1;

    public static final String SEVERITY_DEBUG = "debug";
    public static final String SEVERITY_INFO = "info";
    public static final String SEVERITY_WARN = "warn";
    public static final String SEVERITY_ERROR = "error";
    public static final String SEVERITY_FATAL = "fatal";

    public static final int MAX_MESSAGE_CHARS = 4096;
    public static final int MAX_PAYLOAD_BYTES = 32768;
    public static final int MAX_DIAG_PAYLOAD_BYTES = 180000;
    public static final int MAX_DIAG_DATA_BYTES = 102400;
    public static final int MAX_DOCUMENT_BYTES = 200000;

    private static final String ELLIPSIS = "…";

    /** Time source, so tests can fix the clock. */
    public interface Clock {
        long nowMs();
    }

    private final String hmdmNumber;
    private final String serial;
    private final String launcherVersion;
    private final Sequence sequence;
    private final Clock clock;
    private final TimeZone timeZone;
    private volatile String deviceId;

    public EventDocuments(String hmdmNumber, String serial, String launcherVersion, Sequence sequence,
                          Clock clock, TimeZone timeZone) {
        this.hmdmNumber = hmdmNumber == null ? "" : hmdmNumber;
        this.serial = serial == null || serial.isEmpty() ? "unknown" : serial;
        this.launcherVersion = launcherVersion == null ? "" : launcherVersion;
        this.sequence = sequence;
        this.clock = clock;
        this.timeZone = timeZone;
    }

    /** The player's device id, word for word, once the player has handed it over. Null or empty clears it. */
    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId == null || deviceId.isEmpty() ? null : deviceId;
    }

    // ---- plain lines and events -------------------------------------------------------------------------------

    public BuiltDocument plain(String severity, String message) {
        return plain(severity, message, clock.nowMs(), false);
    }

    public BuiltDocument plain(String severity, String message, long ts, boolean tsEstimated) {
        return make(severity, message, null, null, ts, tsEstimated);
    }

    public BuiltDocument event(String type, String severity, String message, Map<String, ?> payload) {
        return event(type, severity, message, payload, clock.nowMs(), false);
    }

    /**
     * A structured event. The payload is copied, secrets are masked by key name, "v" is put first, and a payload
     * above 32 768 bytes is trimmed (longest strings first, then arrays from the end) and marked truncated:true.
     */
    public BuiltDocument event(String type, String severity, String message, Map<String, ?> payload, long ts,
                               boolean tsEstimated) {
        return make(severity, message, type, fitPayload(payload, MAX_PAYLOAD_BYTES), ts, tsEstimated);
    }

    /** launcher.events.dropped. fromTs and toTs are left out when null (unknown). */
    public BuiltDocument eventsDropped(long dropped, Long fromTs, Long toTs, String reason) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("dropped", dropped);
        if (fromTs != null) {
            p.put("fromTs", fromTs);
        }
        if (toTs != null) {
            p.put("toTs", toTs);
        }
        p.put("reason", reason);
        return event("launcher.events.dropped", SEVERITY_WARN,
                "Event queue " + ("corruptFile".equals(reason) ? "file damaged: " : "full: ") + dropped
                        + (dropped == 1 ? " document dropped" : (("corruptFile".equals(reason) ? " documents lost"
                        : " oldest documents dropped"))), p);
    }

    // ---- long output -------------------------------------------------------------------------------------------

    /** The text with secrets masked (the rules of {@link Redactor}), for callers that put output into a result. */
    public static String redactText(String text) {
        return Redactor.redactText(text);
    }

    /**
     * Splits one section of a command's long output into launcher.diag.chunk documents (contract "chunking"):
     * the text is redacted, cut into chunks of at most 102 400 bytes (at line ends when a line fits, never inside
     * a UTF-8 sequence), halved again when a payload would pass 180 000 bytes. An empty section is one empty chunk.
     */
    public List<BuiltDocument> diagChunks(String diagId, String cmd, String actor, String section, String text,
                                          boolean sectionTruncated) {
        String redacted = Redactor.redactText(text == null ? "" : text);
        int maxBytes = MAX_DIAG_DATA_BYTES;
        while (true) {
            List<String> pieces = split(redacted, maxBytes);
            List<Map<String, Object>> payloads = new ArrayList<>();
            boolean fits = true;
            for (int i = 0; i < pieces.size(); i++) {
                Map<String, Object> p = chunkPayload(diagId, cmd, actor, section, i, pieces.size(), sectionTruncated,
                        pieces.get(i));
                if (maxBytes > 1 && (utf8Length(JsonWriter.write(p)) > MAX_DIAG_PAYLOAD_BYTES
                        || utf8Length(render(0, SEVERITY_INFO, chunkMessage(diagId, section, i, pieces.size()),
                        "launcher.diag.chunk", p, 0, false)) > MAX_DOCUMENT_BYTES)) {
                    fits = false;
                    break;
                }
                payloads.add(p);
            }
            if (fits) {
                List<BuiltDocument> out = new ArrayList<>();
                long ts = clock.nowMs();
                for (int i = 0; i < payloads.size(); i++) {
                    out.add(make(SEVERITY_INFO, chunkMessage(diagId, section, i, payloads.size()),
                            "launcher.diag.chunk", payloads.get(i), ts, false));
                }
                return out;
            }
            maxBytes = Math.max(1, maxBytes / 2);
        }
    }

    /** One chunk with explicit position, for callers that split the text themselves. Data is redacted. */
    public BuiltDocument chunkDocument(String diagId, String cmd, String actor, String section, int index,
                                       int count, boolean sectionTruncated, String data) {
        Map<String, Object> p = chunkPayload(diagId, cmd, actor, section, index, count, sectionTruncated,
                Redactor.redactText(data == null ? "" : data));
        return make(SEVERITY_INFO, chunkMessage(diagId, section, index, count), "launcher.diag.chunk", p,
                clock.nowMs(), false);
    }

    private static String chunkMessage(String diagId, String section, int index, int count) {
        String shortId = diagId.length() > 8 ? diagId.substring(0, 8) : diagId;
        return "Diag " + shortId + " " + section + " " + (index + 1) + "/" + count;
    }

    private static Map<String, Object> chunkPayload(String diagId, String cmd, String actor, String section,
                                                    int index, int count, boolean sectionTruncated, String data) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("v", CONTRACT_VERSION);
        p.put("diagId", diagId);
        p.put("cmd", cmd);
        p.put("actor", actor);
        p.put("section", section);
        p.put("index", index);
        p.put("count", count);
        if (sectionTruncated) {
            p.put("sectionTruncated", true);
        }
        p.put("bytes", utf8Length(data));
        p.put("data", data);
        return p;
    }

    /** Cuts text into pieces of at most maxBytes UTF-8 bytes: at a line end when one is in reach, else anywhere. */
    static List<String> split(String text, int maxBytes) {
        List<String> out = new ArrayList<>();
        int pos = 0;
        int n = text.length();
        if (n == 0) {
            out.add("");
            return out;
        }
        while (pos < n) {
            int end = pos;
            int bytes = 0;
            while (end < n) {
                int cp = text.codePointAt(end);
                int cb = cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
                if (bytes + cb > maxBytes) {
                    break;
                }
                bytes += cb;
                end += Character.charCount(cp);
            }
            if (end == pos) { // maxBytes smaller than one character: take that character
                end = pos + Character.charCount(text.codePointAt(pos));
            }
            if (end < n) {
                int nl = text.lastIndexOf('\n', end - 1);
                if (nl >= pos) {
                    end = nl + 1;
                }
            }
            out.add(text.substring(pos, end));
            pos = end;
        }
        return out;
    }

    // ---- document ----------------------------------------------------------------------------------------------

    private BuiltDocument make(String severity, String message, String type, Map<String, Object> payload, long ts,
                               boolean tsEstimated) {
        long seq = sequence.next();
        return new BuiltDocument(render(seq, severity, message, type, payload, ts, tsEstimated), ts, seq);
    }

    /** The NDJSON line of one document (no line end). The line size is what the contract limits (maxDocumentBytes). */
    private String render(long seq, String severity, String message, String type, Map<String, Object> payload,
                          long ts, boolean tsEstimated) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("source", "hmdm-launcher");
        doc.put("label", "launcher");
        doc.put("hmdmNumber", hmdmNumber);
        doc.put("serial", serial);
        String id = deviceId;
        if (id != null) {
            doc.put("deviceId", id);
        }
        doc.put("launcherVersion", launcherVersion);
        doc.put("seq", seq);
        doc.put("severity", severity);
        doc.put("message", cutMessage(Redactor.redactText(message == null ? "" : message)));
        if (type != null) {
            Map<String, Object> action = new LinkedHashMap<>();
            action.put("type", type);
            action.put("payload", JsonWriter.write(payload));
            doc.put("action", action);
        }
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
        f.setTimeZone(timeZone);
        doc.put("timestamp", f.format(new Date(ts)));
        doc.put("ts", ts);
        if (tsEstimated) {
            doc.put("tsEstimated", true);
        }
        return JsonWriter.write(doc);
    }

    static String cutMessage(String message) {
        String m = message.replace('\n', ' ').replace('\r', ' ');
        if (m.length() <= MAX_MESSAGE_CHARS) {
            return m;
        }
        int end = MAX_MESSAGE_CHARS - 1;
        if (Character.isHighSurrogate(m.charAt(end - 1))) {
            end--;
        }
        return m.substring(0, end) + ELLIPSIS;
    }

    // ---- payload -----------------------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fitPayload(Map<String, ?> payload, int maxBytes) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("v", CONTRACT_VERSION);
        if (payload != null) {
            for (Map.Entry<String, ?> e : payload.entrySet()) {
                if (!"v".equals(e.getKey()) && e.getValue() != null) {
                    p.put(e.getKey(), JsonWriter.copy(e.getValue()));
                }
            }
        }
        Redactor.redactTree(p);
        if (utf8Length(JsonWriter.write(p)) <= maxBytes) {
            return p;
        }
        p.put("truncated", true);
        for (int guard = 0; guard < 100000; guard++) {
            int over = utf8Length(JsonWriter.write(p)) - maxBytes;
            if (over <= 0) {
                return p;
            }
            if (!trimOnce(p, over)) {
                break;
            }
        }
        Map<String, Object> bare = new LinkedHashMap<>();
        bare.put("v", CONTRACT_VERSION);
        bare.put("truncated", true);
        return bare;
    }

    /** Shortens the longest string by "over" bytes, or drops the last element of the longest array. */
    private static boolean trimOnce(Map<String, Object> root, int over) {
        Holder longestString = new Holder();
        Holder longestList = new Holder();
        scan(root, longestString, longestList, true);
        if (longestString.string != null && longestString.bytes > 8) {
            String s = longestString.string;
            int removeBytes = over + 3 + 8;
            int end = s.length();
            int removed = 0;
            while (end > 0 && removed < removeBytes) {
                int cp = s.codePointBefore(end);
                removed += cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
                end -= Character.charCount(cp);
            }
            longestString.set(s.substring(0, end) + ELLIPSIS);
            return true;
        }
        if (longestList.list != null && !longestList.list.isEmpty()) {
            longestList.list.remove(longestList.list.size() - 1);
            return true;
        }
        if (longestString.string != null && longestString.bytes > 3) {
            longestString.set(ELLIPSIS);
            return true;
        }
        return false;
    }

    private static final class Holder {
        String string;
        int bytes = -1;
        Map<String, Object> mapParent;
        String mapKey;
        List<Object> listParent;
        int listIndex;
        List<Object> list;

        void set(String v) {
            if (mapParent != null) {
                mapParent.put(mapKey, v);
            } else {
                listParent.set(listIndex, v);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void scan(Object node, Holder str, Holder lst, boolean top) {
        if (node instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) node).entrySet()) {
                Object v = e.getValue();
                if (v instanceof String) {
                    consider((String) v, str, (Map<String, Object>) node, e.getKey(), null, 0);
                } else {
                    scan(v, str, lst, false);
                }
            }
        } else if (node instanceof List) {
            List<Object> l = (List<Object>) node;
            if (lst.list == null || l.size() > lst.list.size()) {
                lst.list = l;
            }
            for (int i = 0; i < l.size(); i++) {
                Object v = l.get(i);
                if (v instanceof String) {
                    consider((String) v, str, null, null, l, i);
                } else {
                    scan(v, str, lst, false);
                }
            }
        }
    }

    private static void consider(String s, Holder str, Map<String, Object> mapParent, String key,
                                 List<Object> listParent, int index) {
        if (ELLIPSIS.equals(s)) {
            return;
        }
        int b = utf8Length(s);
        if (b > str.bytes) {
            str.bytes = b;
            str.string = s;
            str.mapParent = mapParent;
            str.mapKey = key;
            str.listParent = listParent;
            str.listIndex = index;
        }
    }

    static int utf8Length(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }
}
