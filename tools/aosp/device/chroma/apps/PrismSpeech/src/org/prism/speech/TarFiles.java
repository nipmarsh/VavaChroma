package org.prism.speech;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Reads the plain files of a tar archive (ustar / GNU, sizes in octal), one after the other. No Android classes. */
final class TarFiles {
    interface Target {
        /** Where the file {@code name} (without its folders) goes; null = skip it. */
        OutputStream open(String name) throws IOException;
    }

    private static final int BLOCK = 512;

    /** Up to the end of the archive; an archive cut short is an EOFException. */
    static void read(InputStream in, Target target) throws IOException {
        byte[] head = new byte[BLOCK], buf = new byte[64 * 1024];
        while (true) {
            fill(in, head);
            if (head[0] == 0) return;       // the closing empty block
            String name = text(head, 0, 100);
            long size = octal(head, 124, 12);
            char type = (char) head[156];
            boolean file = type == '0' || type == 0;
            OutputStream out = file ? target.open(name.substring(name.lastIndexOf('/') + 1)) : null;
            try {
                long left = size;
                while (left > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) throw new EOFException("archive cut short");
                    if (out != null) out.write(buf, 0, n);
                    left -= n;
                }
            } finally {
                if (out != null) out.close();
            }
            int pad = (int) (-size & (BLOCK - 1));
            if (pad > 0) fill(in, new byte[pad]);
        }
    }

    private static void fill(InputStream in, byte[] b) throws IOException {
        for (int at = 0, n; at < b.length; at += n) {
            n = in.read(b, at, b.length - at);
            if (n < 0) throw new EOFException("archive cut short");
        }
    }

    private static String text(byte[] b, int at, int max) {
        int n = 0;
        while (n < max && b[at + n] != 0) n++;
        return new String(b, at, n, StandardCharsets.UTF_8);
    }

    private static long octal(byte[] b, int at, int max) throws IOException {
        try {
            return Long.parseUnsignedLong(text(b, at, max).trim(), 8);
        } catch (NumberFormatException e) {
            throw new IOException("bad size in the archive");
        }
    }

    private TarFiles() {}
}
