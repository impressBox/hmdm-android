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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An adbd on the loopback interface, as much of it as the launcher's client meets: CNXN, AUTH token and signature
 * (checked with the key it is given, the way adbd checks adb_keys), OPEN of "shell,v2,raw:" or "shell:" with a few
 * scripted commands. Test helper.
 */
final class FakeAdbd implements AutoCloseable {

    /** The key adbd accepts; null accepts none. */
    volatile RSAPublicKey accepted;
    volatile boolean shellV2 = true;
    /** Answer of {@code id -u}. */
    volatile String uid = "2000";
    /** Cut v2 packets and WRTE blocks into pieces of this many bytes (0 = whole). */
    volatile int pieceBytes = 0;
    /** Do not even answer the CNXN (a port that is open but not adb). */
    volatile boolean silent = false;
    /** The global settings of the fake system, written by "settings put global". */
    final java.util.Map<String, String> settings = new java.util.concurrent.ConcurrentHashMap<>();
    /** An impostor: says exit 0 to a settings write and keeps nothing. */
    volatile boolean ignoreSettingsWrites = false;
    final List<String> services = Collections.synchronizedList(new ArrayList<String>());
    final AtomicInteger connections = new AtomicInteger();
    final AtomicInteger authFailures = new AtomicInteger();
    /** An adbd that checks no key: it answers the CNXN with a CNXN at once. */
    volatile boolean open = false;
    /** Answers the CNXN with bytes that are not a packet. */
    volatile boolean garbage = false;
    /** How many AUTH type 3 (public key) packets came in: a client that never sends its key leaves this at 0. */
    final AtomicInteger publicKeysReceived = new AtomicInteger();
    /** How many AUTH type 2 (signature) packets came in. */
    final AtomicInteger signaturesReceived = new AtomicInteger();

    private final ServerSocket server;
    private volatile boolean stopped;

    FakeAdbd() throws IOException {
        server = new ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (!stopped) {
                try {
                    final Socket s = server.accept();
                    Thread h = new Thread(() -> {
                        try {
                            serve(s);
                        } catch (IOException | RuntimeException | java.security.GeneralSecurityException ignored) {
                            // the client went away
                        } finally {
                            try {
                                s.close();
                            } catch (IOException ignored) {
                                // closed
                            }
                        }
                    });
                    h.setDaemon(true);
                    h.start();
                } catch (IOException e) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    int port() {
        return server.getLocalPort();
    }

    @Override
    public void close() throws IOException {
        stopped = true;
        server.close();
    }

    private void serve(Socket s) throws IOException, java.security.GeneralSecurityException {
        connections.incrementAndGet();
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();
        AdbPacket cnxn = AdbPacket.read(in, 1 << 20);
        if (cnxn.command != AdbPacket.A_CNXN || silent) {
            if (silent) {
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException ignored) {
                    // done
                }
            }
            return;
        }
        if (garbage) {
            out.write("this is not adb at all, just some text".getBytes(StandardCharsets.UTF_8));
            out.flush();
            return;
        }
        if (open) {
            String banner = "device::ro.product.name=fake;features=" + (shellV2 ? "shell_v2,cmd,stat_v2" : "cmd") + "\0";
            new AdbPacket(AdbPacket.A_CNXN, AdbPacket.VERSION, 1 << 20, banner.getBytes(StandardCharsets.UTF_8)).writeTo(out);
            streams(in, out);
            return;
        }
        // auth: up to two tokens (a second one after a wrong signature)
        for (int round = 0; round < 2; round++) {
            byte[] token = new byte[20];
            new Random().nextBytes(token);
            new AdbPacket(AdbPacket.A_AUTH, AdbPacket.AUTH_TOKEN, 0, token).writeTo(out);
            AdbPacket answer = AdbPacket.read(in, 1 << 20);
            if (answer.command == AdbPacket.A_AUTH && answer.arg0 == AdbPacket.AUTH_RSAPUBLICKEY) {
                publicKeysReceived.incrementAndGet();
            }
            if (answer.command == AdbPacket.A_AUTH && answer.arg0 == AdbPacket.AUTH_SIGNATURE) {
                signaturesReceived.incrementAndGet();
            }
            if (answer.command == AdbPacket.A_AUTH && answer.arg0 == AdbPacket.AUTH_SIGNATURE && accepted != null
                    && AdbKeys.verifyToken(accepted, token, answer.data)) {
                String banner = "device::ro.product.name=fake;features=" + (shellV2 ? "shell_v2,cmd,stat_v2" : "cmd") + "\0";
                new AdbPacket(AdbPacket.A_CNXN, AdbPacket.VERSION, 1 << 20, banner.getBytes(StandardCharsets.UTF_8)).writeTo(out);
                streams(in, out);
                return;
            }
            authFailures.incrementAndGet();
        }
    }

    private void streams(InputStream in, OutputStream out) throws IOException {
        while (true) {
            AdbPacket p = AdbPacket.read(in, 1 << 20);
            if (p.command != AdbPacket.A_OPEN) {
                continue;
            }
            String service = new String(p.data, StandardCharsets.UTF_8);
            service = service.endsWith("\0") ? service.substring(0, service.length() - 1) : service;
            services.add(service);
            int local = p.arg0;
            int remote = 77;
            if (!service.startsWith("shell")) {
                new AdbPacket(AdbPacket.A_CLSE, 0, local, null).writeTo(out);
                continue;
            }
            new AdbPacket(AdbPacket.A_OKAY, remote, local, null).writeTo(out);
            boolean v2 = service.startsWith("shell,v2,raw:");
            String cmd = service.substring(service.indexOf(':') + 1);
            // the legacy service gets "<command>; echo "[[IBX-EXIT:$?]]""
            String userCmd = v2 ? cmd : cmd.substring(0, cmd.indexOf("; echo"));
            if (userCmd.equals("sleep")) {
                // never answers: wait for the client's CLSE
                while (true) {
                    AdbPacket q = AdbPacket.read(in, 1 << 20);
                    if (q.command == AdbPacket.A_CLSE) {
                        return;
                    }
                }
            }
            byte[] body;
            int code = 0;
            if (userCmd.equals("id -u")) {
                body = (uid + "\n").getBytes(StandardCharsets.UTF_8);
            } else if (userCmd.equals("echo hi")) {
                body = "hi\n".getBytes(StandardCharsets.UTF_8);
            } else if (userCmd.startsWith("settings put global ")) {
                String[] w = userCmd.split(" ");
                if (!ignoreSettingsWrites) {
                    settings.put(w[3], w[4]);
                }
                body = new byte[0];
            } else if (userCmd.startsWith("settings delete global ")) {
                settings.remove(userCmd.split(" ")[3]);
                body = new byte[0];
            } else if (userCmd.equals("fail")) {
                body = "boom\n".getBytes(StandardCharsets.UTF_8);
                code = 3;
            } else if (userCmd.equals("big")) {
                body = new byte[100_000];
                java.util.Arrays.fill(body, (byte) 'x');
            } else {
                body = ("unknown: " + userCmd + "\n").getBytes(StandardCharsets.UTF_8);
                code = 127;
            }
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            if (v2) {
                // stdout in two parts, one stderr packet, then the exit code
                int half = body.length / 2;
                shellPacket(stream, 1, java.util.Arrays.copyOfRange(body, 0, half));
                shellPacket(stream, 1, java.util.Arrays.copyOfRange(body, half, body.length));
                shellPacket(stream, 2, new byte[0]);
                shellPacket(stream, 3, new byte[]{(byte) code});
            } else {
                // a pty: LF becomes CR LF
                String text = new String(body, StandardCharsets.ISO_8859_1).replace("\n", "\r\n");
                stream.write(text.getBytes(StandardCharsets.ISO_8859_1));
                stream.write(("[[IBX-EXIT:" + code + "]]\r\n").getBytes(StandardCharsets.ISO_8859_1));
            }
            byte[] all = stream.toByteArray();
            int piece = pieceBytes > 0 ? pieceBytes : 40_000;
            for (int off = 0; off < all.length; off += piece) {
                int n = Math.min(piece, all.length - off);
                new AdbPacket(AdbPacket.A_WRTE, remote, local, java.util.Arrays.copyOfRange(all, off, off + n)).writeTo(out);
                // the client acknowledges every WRTE
                AdbPacket ack = AdbPacket.read(in, 1 << 20);
                if (ack.command != AdbPacket.A_OKAY) {
                    throw new IOException("expected OKAY, got " + AdbPacket.commandName(ack.command));
                }
            }
            new AdbPacket(AdbPacket.A_CLSE, remote, local, null).writeTo(out);
        }
    }

    private static void shellPacket(ByteArrayOutputStream out, int id, byte[] data) {
        out.write(id);
        out.write(data.length & 0xff);
        out.write((data.length >> 8) & 0xff);
        out.write((data.length >> 16) & 0xff);
        out.write((data.length >> 24) & 0xff);
        out.write(data, 0, data.length);
    }
}
