package org.prism.projector.core;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Ed25519 signature check (verify only) for OTA manifests: a port of TweetNaCl's {@code crypto_sign_open}
 * (tools/ota/tweetnacl.c) with the strict rules of tools/ota/ota-strict.h on top. Java and the C helper must accept
 * exactly the same signatures, so the rules are the same, in the same order:
 * <ul>
 * <li>the signature is exactly 64 bytes and the key exactly 32;</li>
 * <li>S (sig[32..63], little endian) is below L (no S+L malleability);</li>
 * <li>the key and R (sig[0..31]) are canonical (y, top bit cleared, below 2^255-19) and not one of the
 *     10 small-order encodings;</li>
 * <li>the TweetNaCl equation holds.</li>
 * </ul>
 * Plain JDK only (SHA-512 from MessageDigest, which every Java and Android runtime has).
 */
public final class Ed25519 {
    private Ed25519() {}

    static final byte[] L_BYTES = {
        (byte) 0xed, (byte) 0xd3, (byte) 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58, (byte) 0xd6, (byte) 0x9c, (byte) 0xf7,
        (byte) 0xa2, (byte) 0xde, (byte) 0xf9, (byte) 0xde, 0x14, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x10};

    /** Every encoding (both sign bits) of a point of order dividing 8: same table as ota-strict.h. */
    static final byte[][] SMALL_ORDER = {
        hex("0000000000000000000000000000000000000000000000000000000000000000"),
        hex("0000000000000000000000000000000000000000000000000000000000000080"),
        hex("0100000000000000000000000000000000000000000000000000000000000000"),
        hex("0100000000000000000000000000000000000000000000000000000000000080"),
        hex("26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05"),
        hex("26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc85"),
        hex("c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a"),
        hex("c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac03fa"),
        hex("ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"),
        hex("ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"),
    };

    /** True when sig64 is a good signature of msg by pub32 under the strict rules. Never throws on bad input. */
    public static boolean verify(byte[] pub32, byte[] msg, byte[] sig64) {
        if (pub32 == null || msg == null || sig64 == null) return false;
        if (pub32.length != 32 || sig64.length != 64) return false;
        if (!pointOk(pub32, 0) || !pointOk(sig64, 0) || !sOk(sig64)) return false;
        return equationHolds(pub32, msg, sig64);
    }

    /** 1:1 with ota_ed_point_ok: canonical y and not small order (32 bytes at off). */
    static boolean pointOk(byte[] e, int off) {
        for (byte[] s : SMALL_ORDER) {
            boolean same = true;
            for (int i = 0; i < 32; i++) if (e[off + i] != s[i]) { same = false; break; }
            if (same) return false;
        }
        if ((e[off + 31] & 0x7f) == 0x7f) {
            boolean allff = true;
            for (int i = 30; i >= 1; i--) if ((e[off + i] & 0xff) != 0xff) { allff = false; break; }
            if (allff && (e[off] & 0xff) >= 0xed) return false;
        }
        return true;
    }

    /** S = sig[32..63] (little endian) < L. */
    static boolean sOk(byte[] sig) {
        for (int i = 31; i >= 0; i--) {
            int s = sig[32 + i] & 0xff, l = L_BYTES[i] & 0xff;
            if (s < l) return true;
            if (s > l) return false;
        }
        return false; // S == L
    }

    /** Plain TweetNaCl crypto_sign_open (no strict rules): package-private so the tests can show the strict
     *  checks are what refuse the known forgeries. Lengths must be checked by the caller. */
    static boolean equationHolds(byte[] pk, byte[] msg, byte[] sig) {
        long[][] p = gf4(), q = gf4();
        if (unpackneg(q, pk) != 0) return false;
        byte[] h;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            md.update(sig, 0, 32);
            md.update(pk, 0, 32);
            md.update(msg);
            h = md.digest();
        } catch (NoSuchAlgorithmException e) {
            return false;
        }
        reduce(h);
        scalarmult(p, q, h, 0);
        scalarbase(q, sig, 32);
        add(p, q);
        byte[] t = new byte[32];
        pack(t, p);
        int d = 0;
        for (int i = 0; i < 32; i++) d |= (t[i] ^ sig[i]) & 0xff;
        return d == 0;
    }

    // ------------------------------------------------------------------ field arithmetic (TweetNaCl)

    private static final long[] GF0 = new long[16];
    private static final long[] GF1 = gf(1);
    private static final long[] D = gf(0x78a3, 0x1359, 0x4dca, 0x75eb, 0xd8ab, 0x4141, 0x0a4d, 0x0070, 0xe898,
            0x7779, 0x4079, 0x8cc7, 0xfe73, 0x2b6f, 0x6cee, 0x5203);
    private static final long[] D2 = gf(0xf159, 0x26b2, 0x9b94, 0xebd6, 0xb156, 0x8283, 0x149a, 0x00e0, 0xd130,
            0xeef3, 0x80f2, 0x198e, 0xfce7, 0x56df, 0xd9dc, 0x2406);
    private static final long[] X = gf(0xd51a, 0x8f25, 0x2d60, 0xc956, 0xa7b2, 0x9525, 0xc760, 0x692c, 0xdc5c,
            0xfdd6, 0xe231, 0xc0a4, 0x53fe, 0xcd6e, 0x36d3, 0x2169);
    private static final long[] Y = gf(0x6658, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666,
            0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666);
    private static final long[] I = gf(0xa0b0, 0x4a0e, 0x1b27, 0xc4ee, 0xe478, 0xad2f, 0x1806, 0x2f43, 0xd7a7,
            0x3dfb, 0x0099, 0x2b4d, 0xdf0b, 0x4fc1, 0x2480, 0x2b83);
    private static final long[] L = new long[32];
    static {
        for (int i = 0; i < 32; i++) L[i] = L_BYTES[i] & 0xff;
    }

    private static long[] gf(long... v) {
        long[] o = new long[16];
        System.arraycopy(v, 0, o, 0, v.length);
        return o;
    }

    private static long[][] gf4() {
        return new long[4][16];
    }

    private static void set(long[] r, long[] a) {
        System.arraycopy(a, 0, r, 0, 16);
    }

    private static void car(long[] o) {
        for (int i = 0; i < 16; i++) {
            o[i] += 1L << 16;
            long c = o[i] >> 16;
            o[(i + 1) * (i < 15 ? 1 : 0)] += c - 1 + 37 * (c - 1) * (i == 15 ? 1 : 0);
            o[i] -= c << 16;
        }
    }

    private static void sel(long[] p, long[] q, int b) {
        long c = ~((long) b - 1);
        for (int i = 0; i < 16; i++) {
            long t = c & (p[i] ^ q[i]);
            p[i] ^= t;
            q[i] ^= t;
        }
    }

    private static void pack25519(byte[] o, long[] n) {
        long[] m = new long[16], t = n.clone();
        car(t);
        car(t);
        car(t);
        for (int j = 0; j < 2; j++) {
            m[0] = t[0] - 0xffed;
            for (int i = 1; i < 15; i++) {
                m[i] = t[i] - 0xffff - ((m[i - 1] >> 16) & 1);
                m[i - 1] &= 0xffff;
            }
            m[15] = t[15] - 0x7fff - ((m[14] >> 16) & 1);
            int b = (int) ((m[15] >> 16) & 1);
            m[14] &= 0xffff;
            sel(t, m, 1 - b);
        }
        for (int i = 0; i < 16; i++) {
            o[2 * i] = (byte) t[i];
            o[2 * i + 1] = (byte) (t[i] >> 8);
        }
    }

    private static boolean neq(long[] a, long[] b) {
        byte[] c = new byte[32], d = new byte[32];
        pack25519(c, a);
        pack25519(d, b);
        int r = 0;
        for (int i = 0; i < 32; i++) r |= (c[i] ^ d[i]) & 0xff;
        return r != 0;
    }

    private static int par(long[] a) {
        byte[] d = new byte[32];
        pack25519(d, a);
        return d[0] & 1;
    }

    private static void unpack25519(long[] o, byte[] n) {
        for (int i = 0; i < 16; i++) o[i] = (n[2 * i] & 0xff) + ((long) (n[2 * i + 1] & 0xff) << 8);
        o[15] &= 0x7fff;
    }

    private static void A(long[] o, long[] a, long[] b) {
        for (int i = 0; i < 16; i++) o[i] = a[i] + b[i];
    }

    private static void Z(long[] o, long[] a, long[] b) {
        for (int i = 0; i < 16; i++) o[i] = a[i] - b[i];
    }

    private static void M(long[] o, long[] a, long[] b) {
        long[] t = new long[31];
        for (int i = 0; i < 16; i++) for (int j = 0; j < 16; j++) t[i + j] += a[i] * b[j];
        for (int i = 0; i < 15; i++) t[i] += 38 * t[i + 16];
        System.arraycopy(t, 0, o, 0, 16);
        car(o);
        car(o);
    }

    private static void S(long[] o, long[] a) {
        M(o, a, a);
    }

    private static void pow2523(long[] o, long[] i) {
        long[] c = i.clone();
        for (int a = 250; a >= 0; a--) {
            S(c, c);
            if (a != 1) M(c, c, i);
        }
        set(o, c);
    }

    private static void inv25519(long[] o, long[] i) {
        long[] c = i.clone();
        for (int a = 253; a >= 0; a--) {
            S(c, c);
            if (a != 2 && a != 4) M(c, c, i);
        }
        set(o, c);
    }

    // ------------------------------------------------------------------ points

    private static void add(long[][] p, long[][] q) {
        long[] a = new long[16], b = new long[16], c = new long[16], d = new long[16], t = new long[16],
                e = new long[16], f = new long[16], g = new long[16], h = new long[16];
        Z(a, p[1], p[0]);
        Z(t, q[1], q[0]);
        M(a, a, t);
        A(b, p[0], p[1]);
        A(t, q[0], q[1]);
        M(b, b, t);
        M(c, p[3], q[3]);
        M(c, c, D2);
        M(d, p[2], q[2]);
        A(d, d, d);
        Z(e, b, a);
        Z(f, d, c);
        A(g, d, c);
        A(h, b, a);
        M(p[0], e, f);
        M(p[1], h, g);
        M(p[2], g, f);
        M(p[3], e, h);
    }

    private static void cswap(long[][] p, long[][] q, int b) {
        for (int i = 0; i < 4; i++) sel(p[i], q[i], b);
    }

    private static void pack(byte[] r, long[][] p) {
        long[] tx = new long[16], ty = new long[16], zi = new long[16];
        inv25519(zi, p[2]);
        M(tx, p[0], zi);
        M(ty, p[1], zi);
        pack25519(r, ty);
        r[31] ^= (byte) (par(tx) << 7);
    }

    private static void scalarmult(long[][] p, long[][] q, byte[] s, int off) {
        set(p[0], GF0);
        set(p[1], GF1);
        set(p[2], GF1);
        set(p[3], GF0);
        for (int i = 255; i >= 0; --i) {
            int b = ((s[off + i / 8] & 0xff) >> (i & 7)) & 1;
            cswap(p, q, b);
            add(q, p);
            add(p, p);
            cswap(p, q, b);
        }
    }

    private static void scalarbase(long[][] p, byte[] s, int off) {
        long[][] q = gf4();
        set(q[0], X);
        set(q[1], Y);
        set(q[2], GF1);
        M(q[3], X, Y);
        scalarmult(p, q, s, off);
    }

    private static void modL(byte[] r, long[] x) {
        long carry;
        int i, j;
        for (i = 63; i >= 32; --i) {
            carry = 0;
            for (j = i - 32; j < i - 12; ++j) {
                x[j] += carry - 16 * x[i] * L[j - (i - 32)];
                carry = (x[j] + 128) >> 8;
                x[j] -= carry << 8;
            }
            x[j] += carry;
            x[i] = 0;
        }
        carry = 0;
        for (j = 0; j < 32; j++) {
            x[j] += carry - (x[31] >> 4) * L[j];
            carry = x[j] >> 8;
            x[j] &= 255;
        }
        for (j = 0; j < 32; j++) x[j] -= carry * L[j];
        for (i = 0; i < 32; i++) {
            x[i + 1] += x[i] >> 8;
            r[i] = (byte) (x[i] & 255);
        }
    }

    /** r (64 bytes) = r mod L in its first 32 bytes, rest zero. */
    private static void reduce(byte[] r) {
        long[] x = new long[64];
        for (int i = 0; i < 64; i++) x[i] = r[i] & 0xff;
        for (int i = 0; i < 64; i++) r[i] = 0;
        modL(r, x);
    }

    private static int unpackneg(long[][] r, byte[] p) {
        long[] t = new long[16], chk = new long[16], num = new long[16], den = new long[16], den2 = new long[16],
                den4 = new long[16], den6 = new long[16];
        set(r[2], GF1);
        unpack25519(r[1], p);
        S(num, r[1]);
        M(den, num, D);
        Z(num, num, r[2]);
        A(den, r[2], den);
        S(den2, den);
        S(den4, den2);
        M(den6, den4, den2);
        M(t, den6, num);
        M(t, t, den);
        pow2523(t, t);
        M(t, t, num);
        M(t, t, den);
        M(t, t, den);
        M(r[0], t, den);
        S(chk, r[0]);
        M(chk, chk, den);
        if (neq(chk, num)) M(r[0], r[0], I);
        S(chk, r[0]);
        M(chk, chk, den);
        if (neq(chk, num)) return -1;
        if (par(r[0]) == ((p[31] & 0xff) >> 7)) Z(r[0], GF0, r[0]);
        M(r[3], r[0], r[1]);
        return 0;
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
