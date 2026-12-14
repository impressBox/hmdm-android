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

import java.security.PrivateKey;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The launcher's door to its own adbd: finds out which privilege the local ADB gives (shell, root, none) and runs
 * commands there. The result of the check is kept for a while, so a status heartbeat and a command do not each open a
 * connection. Pure Java; the key, the ports and the clock are given.
 */
public final class AdbShell {

    public enum Level { NONE, SHELL, ROOT }

    /** UNTRUSTED: something answered like adbd, but could not prove it is the system's adbd (see {@link PeerProof}). */
    public enum Status { OK, UNREACHABLE, UNAUTHORIZED, UNTRUSTED, ERROR }

    /** The outcome of one check. */
    public static final class Probe {
        public final Level level;
        public final Status status;
        /** The port that answered, 0 when none did. */
        public final int port;
        /** The uid of the shell ({@code id -u}), -1 when unknown. */
        public final int uid;
        public final String detail;
        public final long atMs;

        Probe(Level level, Status status, int port, int uid, String detail, long atMs) {
            this.level = level;
            this.status = status;
            this.port = port;
            this.uid = uid;
            this.detail = detail;
            this.atMs = atMs;
        }
    }

    /** Gives the private key of the launcher's ADB key pair. */
    public interface KeySource {
        PrivateKey privateKey() throws Exception;
    }

    public static final int CONNECT_TIMEOUT_MS = 1500;
    public static final int PROBE_COMMAND_MS = 5000;
    /** How long a good check is trusted. */
    public static final long OK_TTL_MS = 120_000;
    /** How long a failed check is trusted (adbd may be opened any minute by adbSession). */
    public static final long FAIL_TTL_MS = 20_000;

    private final String host;
    private final Supplier<List<Integer>> ports;
    private final KeySource key;
    private final LongSupplier clock;
    private final PeerProof.Reader proofReader;
    private Probe last;

    /** @param proofReader reads a global setting through the platform; the peer must prove itself with it before it is trusted */
    public AdbShell(String host, Supplier<List<Integer>> ports, KeySource key, LongSupplier clockMs,
                    PeerProof.Reader proofReader) {
        if (proofReader == null) {
            throw new IllegalArgumentException("a peer proof reader is required");
        }
        this.host = host;
        this.ports = ports;
        this.key = key;
        this.clock = clockMs;
        this.proofReader = proofReader;
    }

    /** Without the peer proof: for tests of the other parts only. */
    AdbShell(String host, Supplier<List<Integer>> ports, KeySource key, LongSupplier clockMs) {
        this.host = host;
        this.ports = ports;
        this.key = key;
        this.clock = clockMs;
        this.proofReader = null;
    }

    /** The last check when it is still fresh, otherwise a new one. Blocking (local sockets): not on the main thread. */
    public synchronized Probe probe() {
        long now = clock.getAsLong();
        if (last != null) {
            long ttl = last.status == Status.OK ? OK_TTL_MS : FAIL_TTL_MS;
            if (now - last.atMs < ttl && now >= last.atMs) {
                return last;
            }
        }
        return probeNow();
    }

    /** Always a new check. */
    public synchronized Probe probeNow() {
        Probe best = new Probe(Level.NONE, Status.UNREACHABLE, 0, -1, "no adbd on the local ports", clock.getAsLong());
        PrivateKey k;
        try {
            k = key.privateKey();
        } catch (Exception e) {
            last = new Probe(Level.NONE, Status.ERROR, 0, -1, "no ADB key: " + e.getClass().getSimpleName(), clock.getAsLong());
            return last;
        }
        for (int port : ports.get()) {
            try (AdbClient c = AdbClient.connect(host, port, k, CONNECT_TIMEOUT_MS)) {
                ShellResult r = c.shell("id -u", PROBE_COMMAND_MS, 64);
                int uid = parseUid(r.text());
                Level level = uid == 0 ? Level.ROOT : uid == 2000 ? Level.SHELL : Level.NONE;
                if (level != Level.NONE && proofReader != null) {
                    final int proofPort = port;
                    final PrivateKey proofKey = k;
                    PeerProof.Outcome o = PeerProof.verify(cmd -> runOnce(proofKey, proofPort, cmd), proofReader,
                            PeerProof::randomNonce);
                    if (!o.trusted) {
                        // an answer that cannot be proved is no answer: no level, no exec, no self-grant
                        best = new Probe(Level.NONE, Status.UNTRUSTED, port, -1, "peer proof failed: " + o.detail, clock.getAsLong());
                        continue;
                    }
                }
                String detail = r.timedOut ? "id -u timed out" : "uid " + uid;
                last = new Probe(level, level == Level.NONE ? Status.ERROR : Status.OK, port, uid, detail, clock.getAsLong());
                return last;
            } catch (AdbException e) {
                // keep the most informative failure: an unauthorized key says more than a closed port
                if (best.status != Status.UNTRUSTED
                        && (best.status == Status.UNREACHABLE || e.kind == AdbException.Kind.UNAUTHORIZED)) {
                    Status s = e.kind == AdbException.Kind.UNREACHABLE ? Status.UNREACHABLE
                            : e.kind == AdbException.Kind.UNAUTHORIZED ? Status.UNAUTHORIZED : Status.ERROR;
                    best = new Probe(Level.NONE, s, port, -1, e.getMessage(), clock.getAsLong());
                }
            }
        }
        last = new Probe(best.level, best.status, best.port, best.uid, best.detail, clock.getAsLong());
        return last;
    }

    /**
     * Runs one command through adbd. The caller has checked the allow-list.
     *
     * @throws AdbException UNREACHABLE or UNAUTHORIZED when there is no shell level (the next probe then looks again)
     */
    public ShellResult run(String command, int timeoutMs, int maxOutputBytes) throws AdbException {
        Probe p = probe();
        if (p.status != Status.OK) {
            AdbException.Kind kind = p.status == Status.UNAUTHORIZED ? AdbException.Kind.UNAUTHORIZED
                    : p.status == Status.UNREACHABLE ? AdbException.Kind.UNREACHABLE : AdbException.Kind.PROTOCOL;
            throw new AdbException(kind, p.detail);
        }
        PrivateKey k;
        try {
            k = key.privateKey();
        } catch (Exception e) {
            throw new AdbException(AdbException.Kind.PROTOCOL, "no ADB key: " + e.getClass().getSimpleName());
        }
        try (AdbClient c = AdbClient.connect(host, p.port, k, CONNECT_TIMEOUT_MS)) {
            return c.shell(command, timeoutMs, maxOutputBytes);
        } catch (AdbException e) {
            if (e.kind == AdbException.Kind.UNREACHABLE || e.kind == AdbException.Kind.UNAUTHORIZED) {
                synchronized (this) {
                    last = null;
                }
            }
            throw e;
        }
    }

    // one command on its own connection; the exit code, null when it timed out
    private Integer runOnce(PrivateKey k, int port, String command) throws AdbException {
        try (AdbClient c = AdbClient.connect(host, port, k, CONNECT_TIMEOUT_MS)) {
            ShellResult r = c.shell(command, PROBE_COMMAND_MS, 256);
            return r.timedOut ? null : r.exitCode;
        }
    }

    /** The last check without looking again; null before the first one. */
    public synchronized Probe lastProbe() {
        return last;
    }

    static int parseUid(String text) {
        String t = text.trim();
        if (t.isEmpty() || t.length() > 10) {
            return -1;
        }
        for (int i = 0; i < t.length(); i++) {
            if (!Character.isDigit(t.charAt(i))) {
                return -1;
            }
        }
        return Integer.parseInt(t);
    }
}
