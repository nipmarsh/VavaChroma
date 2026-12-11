package org.vavachroma.toolbox;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Runs one shell command through the projector's own ADB daemon (127.0.0.1:5555), as the "shell" user.
 * The Chroma's firmware is a userdebug build with network ADB on port 5555 and ro.adb.secure=0: adbd accepts a
 * connection without the RSA handshake, so this minimal client (CNXN, OPEN, WRTE/OKAY, CLSE) is enough.
 * If adbd asks for AUTH, the command fails with an explicit message.
 */
final class LocalAdb {
    private static final int CNXN = 0x4e584e43, OPEN = 0x4e45504f, OKAY = 0x59414b4f, CLSE = 0x45534c43,
            WRTE = 0x45545257, AUTH = 0x48545541;
    private static final int VERSION = 0x01000000, MAX_DATA = 4096;

    private LocalAdb() {}

    /** Runs "sh -c command" and returns its output (stdout and stderr). */
    static String shell(String command, int timeoutMs) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", 5555), timeoutMs);
            s.setSoTimeout(timeoutMs);
            OutputStream out = s.getOutputStream();
            DataInputStream in = new DataInputStream(s.getInputStream());

            send(out, CNXN, VERSION, MAX_DATA, "host::\0");
            int[] h = new int[6];
            byte[] data = read(in, h);
            if (h[0] == AUTH) throw new IOException("adbd asks for authorization (ro.adb.secure=1)");
            if (h[0] != CNXN) throw new IOException("unexpected answer from adbd: " + Integer.toHexString(h[0]));

            final int local = 1;
            send(out, OPEN, local, 0, "shell:" + command + "\0");
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            while (true) {
                data = read(in, h);
                if (h[0] == WRTE) {
                    result.write(data);
                    send(out, OKAY, local, h[1], "");
                } else if (h[0] == CLSE) {
                    if (h[1] != 0) send(out, CLSE, local, h[1], "");
                    break;
                } else if (h[0] != OKAY) {
                    throw new IOException("message adbd inattendu: " + Integer.toHexString(h[0]));
                }
            }
            return new String(result.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void send(OutputStream out, int cmd, int arg0, int arg1, String payload) throws IOException {
        byte[] data = payload.getBytes(StandardCharsets.UTF_8);
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        ByteBuffer h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~cmd);
        out.write(h.array());
        out.write(data);
        out.flush();
    }

    private static byte[] read(DataInputStream in, int[] header) throws IOException {
        byte[] raw = new byte[24];
        in.readFully(raw);
        ByteBuffer h = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 6; i++) header[i] = h.getInt();
        if (header[3] < 0 || header[3] > 1024 * 1024) throw new IOException("message adbd invalide");
        byte[] data = new byte[header[3]];
        in.readFully(data);
        return data;
    }
}
