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

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A minimal ADB client for the device's own adbd (127.0.0.1): connects, answers the AUTH token with a signature of the
 * launcher's key, and runs one shell command at a time. Pure Java on a plain socket, so a fake adbd can be tested
 * in the JVM.
 *
 * It never offers its public key to adbd (AUTH type 3): on a device where the key is not in adb_keys that would put a
 * "Allow USB debugging?" dialog over the player. An unknown key is {@link AdbException.Kind#UNAUTHORIZED}; the Writer
 * authorises the key (P3.9).
 *
 * Shell: "shell,v2,raw:" when adbd lists the shell_v2 feature (separate exit code, no CR/LF rewriting), otherwise the
 * old "shell:" service with an exit marker echoed after the command (the command has passed the allow-list, so the
 * appended text cannot be altered by it).
 */
public final class AdbClient implements Closeable {

    private static final int LOCAL_ID = 1;
    private static final int READ_LIMIT = 1024 * 1024;
    private static final String MARKER_PREFIX = "[[IBX-EXIT:";
    private static final Pattern MARKER = Pattern.compile("\\[\\[IBX-EXIT:(\\d{1,3})\\]\\]\\r?\\n?$");

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final Set<String> features;
    private final int maxData;

    private AdbClient(Socket socket, Set<String> features, int maxData) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
        this.features = features;
        this.maxData = maxData;
    }

    /**
     * Connects and authenticates.
     *
     * @param timeoutMs for the connect and for each answer of the handshake
     */
    public static AdbClient connect(String host, int port, PrivateKey key, int timeoutMs) throws AdbException {
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
        } catch (IOException e) {
            closeQuietly(s);
            throw new AdbException(AdbException.Kind.UNREACHABLE, "cannot connect to " + host + ":" + port + ": " + e.getMessage(), e);
        }
        try {
            return handshake(s, key);
        } catch (AdbException e) {
            closeQuietly(s);
            throw e;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            closeQuietly(s);
            if (e instanceof SocketTimeoutException) {
                throw new AdbException(AdbException.Kind.UNREACHABLE, "adbd did not answer", e);
            }
            throw new AdbException(AdbException.Kind.PROTOCOL, "handshake failed: " + e.getMessage(), e);
        }
    }

    private static AdbClient handshake(Socket s, PrivateKey key) throws IOException, GeneralSecurityException {
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();
        new AdbPacket(AdbPacket.A_CNXN, AdbPacket.VERSION, AdbPacket.MAX_DATA,
                "host::features=shell_v2,cmd\0".getBytes(StandardCharsets.UTF_8)).writeTo(out);
        boolean signed = false;
        for (int round = 0; round < 4; round++) {
            AdbPacket p = AdbPacket.read(in, READ_LIMIT);
            if (p.command == AdbPacket.A_CNXN) {
                int max = p.arg1 > 0 ? Math.min(p.arg1, AdbPacket.MAX_DATA) : 4096;
                return new AdbClient(s, parseFeatures(p.data), max);
            }
            if (p.command == AdbPacket.A_AUTH && p.arg0 == AdbPacket.AUTH_TOKEN) {
                if (signed) {
                    throw new AdbException(AdbException.Kind.UNAUTHORIZED,
                            "adbd does not accept the launcher's key (it is not in adb_keys)");
                }
                new AdbPacket(AdbPacket.A_AUTH, AdbPacket.AUTH_SIGNATURE, 0, AdbKeys.signToken(key, p.data)).writeTo(out);
                signed = true;
                continue;
            }
            throw new AdbException(AdbException.Kind.PROTOCOL, "unexpected " + AdbPacket.commandName(p.command) + " in the handshake");
        }
        throw new AdbException(AdbException.Kind.PROTOCOL, "no connection after the handshake");
    }

    static Set<String> parseFeatures(byte[] banner) {
        String text = new String(banner, StandardCharsets.UTF_8);
        Set<String> set = new HashSet<>();
        int i = text.indexOf("features=");
        if (i >= 0) {
            String rest = text.substring(i + "features=".length());
            int end = 0;
            while (end < rest.length() && rest.charAt(end) != ';' && rest.charAt(end) != 0) {
                end++;
            }
            for (String f : rest.substring(0, end).split(",")) {
                if (!f.isEmpty()) {
                    set.add(f);
                }
            }
        }
        return set;
    }

    public boolean hasFeature(String name) {
        return features.contains(name);
    }

    /**
     * Runs one command and collects its output.
     *
     * @param timeoutMs     the whole command, from the OPEN; when it passes, the stream is closed and the result says timedOut
     * @param maxOutputBytes cap of the kept output
     */
    public ShellResult shell(String command, int timeoutMs, int maxOutputBytes) throws AdbException {
        final boolean v2 = features.contains("shell_v2");
        String service = v2 ? "shell,v2,raw:" + command
                : "shell:" + command + "; echo \"" + MARKER_PREFIX + "$?]]\"";
        long began = System.nanoTime();
        long deadline = began + timeoutMs * 1_000_000L;
        OutputCollector collector = new OutputCollector(maxOutputBytes);
        final Integer[] exit = new Integer[1];
        ShellV2Decoder decoder = v2 ? new ShellV2Decoder(new ShellV2Decoder.Sink() {
            @Override
            public void data(int id, byte[] buf, int off, int len) {
                collector.append(buf, off, len);
            }

            @Override
            public void exit(int code) {
                exit[0] = code;
            }
        }) : null;
        boolean timedOut = false;
        try {
            new AdbPacket(AdbPacket.A_OPEN, LOCAL_ID, 0, (service + "\0").getBytes(StandardCharsets.UTF_8)).writeTo(out);
            AdbPacket first = readBefore(deadline);
            if (first == null) {
                throw new AdbException(AdbException.Kind.PROTOCOL, "adbd did not answer the OPEN in time");
            }
            if (first.command == AdbPacket.A_CLSE) {
                throw new AdbException(AdbException.Kind.REFUSED, "adbd refused the shell service");
            }
            if (first.command != AdbPacket.A_OKAY) {
                throw new AdbException(AdbException.Kind.PROTOCOL, "unexpected " + AdbPacket.commandName(first.command) + " after OPEN");
            }
            int remoteId = first.arg0;
            while (true) {
                AdbPacket p = readBefore(deadline);
                if (p == null) {
                    timedOut = true;
                    new AdbPacket(AdbPacket.A_CLSE, LOCAL_ID, remoteId, null).writeTo(out);
                    break;
                }
                if (p.command == AdbPacket.A_WRTE) {
                    new AdbPacket(AdbPacket.A_OKAY, LOCAL_ID, remoteId, null).writeTo(out);
                    if (decoder != null) {
                        decoder.feed(p.data, 0, p.data.length);
                    } else {
                        collector.append(p.data, 0, p.data.length);
                    }
                } else if (p.command == AdbPacket.A_CLSE) {
                    break;
                }
                // OKAY and anything else: nothing to do
            }
        } catch (AdbException e) {
            throw e;
        } catch (IllegalStateException e) {
            throw new AdbException(AdbException.Kind.PROTOCOL, e.getMessage(), e);
        } catch (IOException e) {
            throw new AdbException(AdbException.Kind.PROTOCOL, "connection lost: " + e.getMessage(), e);
        }
        Integer code = exit[0];
        boolean crlf = false;
        if (!v2) {
            crlf = true;
            Matcher m = MARKER.matcher(new String(collector.tail(), StandardCharsets.ISO_8859_1));
            if (m.find()) {
                code = Integer.parseInt(m.group(1));
                collector.dropTrailing(m.end() - m.start());
            }
        }
        byte[] bytes = collector.bytes();
        if (crlf) {
            bytes = stripCr(bytes);
        }
        long tookMs = (System.nanoTime() - began) / 1_000_000L;
        return new ShellResult(timedOut ? null : code, bytes, collector.totalBytes(), collector.truncated(), timedOut, tookMs);
    }

    // The next packet, or null when the deadline came first
    private AdbPacket readBefore(long deadlineNanos) throws IOException {
        long left = (deadlineNanos - System.nanoTime()) / 1_000_000L;
        if (left <= 0) {
            return null;
        }
        socket.setSoTimeout((int) Math.min(left, Integer.MAX_VALUE));
        try {
            return AdbPacket.read(in, READ_LIMIT);
        } catch (SocketTimeoutException e) {
            return null;
        }
    }

    /** The old shell service runs on a pty that turns LF into CR LF. */
    static byte[] stripCr(byte[] b) {
        byte[] out = new byte[b.length];
        int n = 0;
        for (int i = 0; i < b.length; i++) {
            if (b[i] == '\r' && i + 1 < b.length && b[i + 1] == '\n') {
                continue;
            }
            out[n++] = b[i];
        }
        return java.util.Arrays.copyOf(out, n);
    }

    @Override
    public void close() {
        closeQuietly(socket);
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }

    int maxData() {
        return maxData;
    }
}
