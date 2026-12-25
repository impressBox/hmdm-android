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

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;

/**
 * The launcher's own canary listeners and the connects to them (no root). Listens on 127.0.0.1:C1, 127.0.0.1:C2 and
 * [::1]:C1 and connects to each: a refusal while the listener is up means the rule of that half is loaded, an
 * accepted connection means it is gone, and no listener (port taken, no IPv6) or a timeout is "unknown", never "gone".
 * Plain sockets, so it runs in the JVM tests; there the connects are accepted because no rule exists.
 */
public class CanaryListeners {

    public static final int CONNECT_TIMEOUT_MS = 500;

    private static final class Listener {
        final InetAddress addr;
        final int port;
        ServerSocket socket;
        Thread thread;

        Listener(InetAddress addr, int port) {
            this.addr = addr;
            this.port = port;
        }

        boolean up() {
            return socket != null && !socket.isClosed();
        }
    }

    private final Listener v4in;
    private final Listener v4out;
    private final Listener v6in;

    public CanaryListeners(int canaryIn, int canaryLocal) {
        InetAddress v4 = loopback("127.0.0.1");
        InetAddress v6 = loopback("::1");
        v4in = new Listener(v4, canaryIn);
        v4out = new Listener(v4, canaryLocal);
        v6in = new Listener(v6, canaryIn);
    }

    private static InetAddress loopback(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (IOException e) {
            return null;
        }
    }

    /** Opens the listeners that are not open. Never throws; a listener that cannot be opened stays down. */
    public synchronized void ensureListening() {
        for (Listener l : all()) {
            if (l.addr == null || l.up()) {
                continue;
            }
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(l.addr, l.port), 4);
                l.socket = s;
                final ServerSocket server = s;
                l.thread = new Thread(() -> accept(server), "impressbox-canary-" + l.port);
                l.thread.setDaemon(true);
                l.thread.start();
            } catch (IOException | RuntimeException e) {
                l.socket = null;
            }
        }
    }

    private static void accept(ServerSocket s) {
        while (!s.isClosed()) {
            try (Socket c = s.accept()) {
                // the connect is the whole test: nothing is read or written
            } catch (IOException e) {
                return;
            }
        }
    }

    public synchronized void close() {
        for (Listener l : all()) {
            if (l.socket != null) {
                try {
                    l.socket.close();
                } catch (IOException ignored) {
                    // closing
                }
                l.socket = null;
            }
        }
    }

    /** True when at least one listener is open. */
    public synchronized boolean listening() {
        for (Listener l : all()) {
            if (l.up()) {
                return true;
            }
        }
        return false;
    }

    /** The three connects. Opens the listeners first. */
    public synchronized Canaries check() {
        ensureListening();
        return new Canaries(connect(v4in), connect(v4out), connect(v6in));
    }

    private static CanaryResult connect(Listener l) {
        if (!l.up()) {
            return CanaryResult.UNKNOWN;
        }
        return connectOnce(l.addr, l.port, CONNECT_TIMEOUT_MS);
    }

    /**
     * One fresh TCP connect, nothing cached: accepted, refused (the peer or a rule answered "connection refused") or
     * unknown (timeout, no route, any other error). Used for the launcher's own check of the adbd port.
     */
    public static CanaryResult connectOnce(InetAddress addr, int port, int timeoutMs) {
        if (addr == null) {
            return CanaryResult.UNKNOWN;
        }
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(addr, port), timeoutMs);
            return CanaryResult.ACCEPTED;
        } catch (ConnectException e) {
            String m = e.getMessage();
            return m != null && m.toLowerCase(java.util.Locale.ROOT).contains("refused") ? CanaryResult.REFUSED
                    : CanaryResult.UNKNOWN;
        } catch (SocketTimeoutException e) {
            return CanaryResult.UNKNOWN;
        } catch (IOException | RuntimeException e) {
            return CanaryResult.UNKNOWN;
        }
    }

    private List<Listener> all() {
        List<Listener> l = new ArrayList<>();
        l.add(v4in);
        l.add(v4out);
        l.add(v6in);
        return l;
    }
}
