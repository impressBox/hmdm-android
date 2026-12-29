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
package com.hmdm.launcher.impressbox.shell;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Measures how an adbd port answers, without changing anything: connect, send the CNXN banner, read the first reply and
 * close. The measurement NEVER sends the launcher's public key (AUTH type 3) and never signs a token (type 2): those would
 * make adbd ask the screen's user "Allow USB debugging?" on devices that check keys. Only the first reply is looked at.
 *
 * <ul>
 *   <li>{@code closed}: the connection is refused;</li>
 *   <li>{@code key}: the first reply is an AUTH token, so adbd wants a trusted key;</li>
 *   <li>{@code none}: the first reply is CNXN, so adbd accepts the connection without a key;</li>
 *   <li>{@code unknown}: anything else (no answer in time, not ADB, garbage, filtered port).</li>
 * </ul>
 *
 * Pure Java on plain sockets, so a fake adbd can be tested in the JVM.
 */
public final class AdbExposureProbe {

    public enum State {
        CLOSED("closed"), KEY("key"), NONE("none"), UNKNOWN("unknown");

        public final String value;

        State(String value) {
            this.value = value;
        }
    }

    /** Time budget of one address (connect and first reply together). */
    public static final int PER_ADDRESS_MS = 2_000;

    private AdbExposureProbe() {
    }

    /** What the first reply to our CNXN says. Null (no reply, closed without a word) is unknown. */
    public static State classifyFirstReply(AdbPacket first) {
        if (first == null) {
            return State.UNKNOWN;
        }
        if (first.command == AdbPacket.A_CNXN) {
            return State.NONE;
        }
        if (first.command == AdbPacket.A_AUTH && first.arg0 == AdbPacket.AUTH_TOKEN) {
            return State.KEY;
        }
        return State.UNKNOWN;
    }

    /** One address. Never throws; at most {@code budgetMs} (and never more than {@link #PER_ADDRESS_MS}). */
    public static State probe(String host, int port, int budgetMs) {
        int budget = Math.max(100, Math.min(budgetMs, PER_ADDRESS_MS));
        long deadline = System.nanoTime() + budget * 1_000_000L;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), budget);
            long left = (deadline - System.nanoTime()) / 1_000_000L;
            if (left <= 0) {
                return State.UNKNOWN;
            }
            s.setSoTimeout((int) left);
            OutputStream out = s.getOutputStream();
            InputStream in = s.getInputStream();
            new AdbPacket(AdbPacket.A_CNXN, AdbPacket.VERSION, AdbPacket.MAX_DATA,
                    "host::\0".getBytes(StandardCharsets.UTF_8)).writeTo(out);
            return classifyFirstReply(AdbPacket.read(in, 4096));
        } catch (ConnectException e) {
            return State.CLOSED;
        } catch (IOException | RuntimeException e) {
            return State.UNKNOWN;
        }
    }

    /**
     * Several addresses at once, so the whole measurement takes about one budget. Key: the address as given. An address
     * whose probe did not finish is unknown.
     */
    public static Map<String, State> probeAll(List<String> hosts, int port, int budgetMs) {
        Map<String, State> result = new LinkedHashMap<>();
        if (hosts.isEmpty()) {
            return result;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(hosts.size(), 8), r -> {
            Thread t = new Thread(r, "impressbox-adb-exposure");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<State>> futures = new ArrayList<>();
            for (final String host : hosts) {
                futures.add(pool.submit(() -> probe(host, port, budgetMs)));
            }
            long deadline = System.nanoTime() + (PER_ADDRESS_MS + 500L) * 1_000_000L;
            for (int i = 0; i < hosts.size(); i++) {
                State st = State.UNKNOWN;
                try {
                    long left = Math.max(1, (deadline - System.nanoTime()) / 1_000_000L);
                    st = futures.get(i).get(left, TimeUnit.MILLISECONDS);
                } catch (Exception e) {
                    futures.get(i).cancel(true);
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                }
                result.put(hosts.get(i), st);
            }
        } finally {
            pool.shutdownNow();
        }
        return result;
    }
}
