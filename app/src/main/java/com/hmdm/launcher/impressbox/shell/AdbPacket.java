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

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * One packet of the ADB wire protocol: a 24-byte header of six little-endian 32-bit words (command, arg0, arg1,
 * data length, data checksum, command xor 0xffffffff) followed by the data. Pure Java.
 *
 * The checksum is not sent (0) and not checked: protocol version 0x01000001 and later dropped it.
 */
public final class AdbPacket {

    public static final int A_SYNC = 0x434e5953;
    public static final int A_CNXN = 0x4e584e43;
    public static final int A_OPEN = 0x4e45504f;
    public static final int A_OKAY = 0x59414b4f;
    public static final int A_CLSE = 0x45534c43;
    public static final int A_WRTE = 0x45545257;
    public static final int A_AUTH = 0x48545541;

    public static final int AUTH_TOKEN = 1;
    public static final int AUTH_SIGNATURE = 2;
    public static final int AUTH_RSAPUBLICKEY = 3;

    public static final int VERSION = 0x01000001;
    /** The largest data block of one packet that this client sends or accepts. */
    public static final int MAX_DATA = 256 * 1024;

    public static final int HEADER_BYTES = 24;

    public final int command;
    public final int arg0;
    public final int arg1;
    /** Never null. */
    public final byte[] data;

    public AdbPacket(int command, int arg0, int arg1, byte[] data) {
        this.command = command;
        this.arg0 = arg0;
        this.arg1 = arg1;
        this.data = data == null ? new byte[0] : data;
    }

    public byte[] encode() {
        ByteBuffer b = ByteBuffer.allocate(HEADER_BYTES + data.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(command).putInt(arg0).putInt(arg1).putInt(data.length).putInt(0).putInt(~command);
        b.put(data);
        return b.array();
    }

    public void writeTo(OutputStream out) throws IOException {
        out.write(encode());
        out.flush();
    }

    /**
     * Reads one packet. Throws EOFException when the stream ends, IOException (message "bad packet") when the magic
     * word does not match or the data is longer than {@code maxData}.
     */
    public static AdbPacket read(InputStream in, int maxData) throws IOException {
        byte[] head = new byte[HEADER_BYTES];
        DataInputStream din = new DataInputStream(in);
        try {
            din.readFully(head);
        } catch (EOFException e) {
            throw new EOFException("adbd closed the connection");
        }
        ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        int command = h.getInt();
        int arg0 = h.getInt();
        int arg1 = h.getInt();
        int length = h.getInt();
        h.getInt(); // checksum, not used
        int magic = h.getInt();
        if (magic != ~command) {
            throw new IOException("bad packet: magic does not match the command");
        }
        if (length < 0 || length > maxData) {
            throw new IOException("bad packet: data length " + length);
        }
        byte[] data = new byte[length];
        din.readFully(data);
        return new AdbPacket(command, arg0, arg1, data);
    }

    public static String commandName(int command) {
        switch (command) {
            case A_SYNC: return "SYNC";
            case A_CNXN: return "CNXN";
            case A_OPEN: return "OPEN";
            case A_OKAY: return "OKAY";
            case A_CLSE: return "CLSE";
            case A_WRTE: return "WRTE";
            case A_AUTH: return "AUTH";
            default: return "0x" + Integer.toHexString(command);
        }
    }
}
