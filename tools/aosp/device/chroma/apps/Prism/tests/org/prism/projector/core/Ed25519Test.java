package org.prism.projector.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.prism.projector.core.Ed25519.hex;

import java.math.BigInteger;
import org.junit.Test;

/** Strict Ed25519: the same cases as tools/tests/test_ota_sign.py (C side, ota-strict.h). */
public class Ed25519Test {
    // RFC 8032 section 7.1, tests 1 to 3
    static final byte[] PUB1 = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
    static final byte[] MSG1 = new byte[0];
    static final byte[] SIG1 = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155"
            + "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b");
    static final byte[] PUB2 = hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c");
    static final byte[] MSG2 = hex("72");
    static final byte[] SIG2 = hex("92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da"
            + "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00");
    static final byte[] PUB3 = hex("fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025");
    static final byte[] MSG3 = hex("af82");
    static final byte[] SIG3 = hex("6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac"
            + "18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a");

    static final BigInteger L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));

    /** identity R || zero S: plain TweetNaCl accepts it for any key whose point is small order */
    static final byte[] IDENTITY_SIG = new byte[64];
    static {
        IDENTITY_SIG[0] = 1;
    }

    private static byte[] withS(byte[] sig, BigInteger s) {
        byte[] out = sig.clone();
        byte[] be = s.toByteArray(); // big endian, maybe with a leading 0
        for (int i = 0; i < 32; i++) out[32 + i] = 0;
        for (int i = 0; i < be.length && i < 32; i++) out[32 + i] = be[be.length - 1 - i];
        return out;
    }

    private static BigInteger sOf(byte[] sig) {
        byte[] be = new byte[33];
        for (int i = 0; i < 32; i++) be[32 - i] = sig[32 + i];
        return new BigInteger(be);
    }

    @Test
    public void rfc8032Vectors1to3() {
        assertTrue(Ed25519.verify(PUB1, MSG1, SIG1));
        assertTrue(Ed25519.verify(PUB2, MSG2, SIG2));
        assertTrue(Ed25519.verify(PUB3, MSG3, SIG3));
    }

    @Test
    public void fixtureSignatureFromOtaSignVerifies() {
        assertTrue(Ed25519.verify(OtaFixtures.PUB, OtaFixtures.JSON, OtaFixtures.SIG));
    }

    @Test
    public void flippedBitFails() {
        for (int bit = 0; bit < 512; bit += 7) {
            byte[] s = SIG2.clone();
            s[bit / 8] ^= (byte) (1 << (bit % 8));
            assertFalse("sig bit " + bit, Ed25519.verify(PUB2, MSG2, s));
        }
        byte[] m = MSG2.clone();
        m[0] ^= 1;
        assertFalse(Ed25519.verify(PUB2, m, SIG2));
        byte[] j = OtaFixtures.JSON.clone();
        j[10] ^= 0x20;
        assertFalse(Ed25519.verify(OtaFixtures.PUB, j, OtaFixtures.SIG));
    }

    @Test
    public void flippedByteInSFails() {
        byte[] s = SIG1.clone();
        s[40] ^= (byte) 0xff;
        assertFalse(Ed25519.verify(PUB1, MSG1, s));
    }

    @Test
    public void wrongKeyFails() {
        assertFalse(Ed25519.verify(PUB2, MSG1, SIG1));
        assertFalse(Ed25519.verify(PUB1, MSG2, SIG2));
        assertFalse(Ed25519.verify(PUB1, OtaFixtures.JSON, OtaFixtures.SIG));
    }

    @Test
    public void sPlusLRefused() {
        byte[] mal = withS(SIG1, sOf(SIG1).add(L));
        assertTrue("S+L still fits 32 bytes", sOf(SIG1).add(L).bitLength() <= 256);
        assertTrue("plain TweetNaCl accepts S+L", Ed25519.equationHolds(PUB1, MSG1, mal));
        assertFalse(Ed25519.verify(PUB1, MSG1, mal));
    }

    @Test
    public void sEqualToLRefused() {
        assertFalse(Ed25519.verify(PUB1, MSG1, withS(SIG1, L)));
        assertTrue(Ed25519.verify(PUB1, MSG1, withS(SIG1, sOf(SIG1)))); // the helper itself is sound
    }

    @Test
    public void identityKeyForgeryRefused() {
        byte[] id = hex("0100000000000000000000000000000000000000000000000000000000000000");
        assertTrue("plain TweetNaCl accepts it", Ed25519.equationHolds(id, MSG1, IDENTITY_SIG));
        assertTrue("plain TweetNaCl accepts it", Ed25519.equationHolds(id, OtaFixtures.JSON, IDENTITY_SIG));
        assertFalse(Ed25519.verify(id, MSG1, IDENTITY_SIG));
        assertFalse(Ed25519.verify(id, OtaFixtures.JSON, IDENTITY_SIG));
    }

    @Test
    public void smallOrderKeysRefused() {
        for (byte[] k : Ed25519.SMALL_ORDER) {
            assertFalse(Ed25519.verify(k, MSG1, IDENTITY_SIG));
            assertFalse(Ed25519.verify(k, MSG1, SIG1));
        }
        // identity with the sign bit set: plain TweetNaCl accepts the forgery, strict does not
        byte[] idSign = hex("0100000000000000000000000000000000000000000000000000000000000080");
        assertTrue(Ed25519.equationHolds(idSign, MSG2, IDENTITY_SIG));
        assertFalse(Ed25519.verify(idSign, MSG2, IDENTITY_SIG));
    }

    @Test
    public void nonCanonicalKeysRefused() {
        // y = p + 1 (same point as y = 1, the identity): plain TweetNaCl accepts the forgery
        byte[] pPlus1 = hex("eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f");
        assertTrue(Ed25519.equationHolds(pPlus1, MSG1, IDENTITY_SIG));
        assertFalse(Ed25519.verify(pPlus1, MSG1, IDENTITY_SIG));
        // every y in p..2^255-1, both sign bits
        for (int low = 0xed; low <= 0xff; low++) {
            for (int top : new int[] {0x7f, 0xff}) {
                byte[] k = new byte[32];
                java.util.Arrays.fill(k, (byte) 0xff);
                k[0] = (byte) low;
                k[31] = (byte) top;
                assertFalse(Ed25519.pointOk(k, 0));
                assertFalse(Ed25519.verify(k, MSG1, IDENTITY_SIG));
            }
        }
        byte[] pMinus2 = hex("ebffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f");
        assertTrue("y = p - 2 is canonical", Ed25519.pointOk(pMinus2, 0));
    }

    @Test
    public void smallOrderOrNonCanonicalRRefused() {
        for (byte[] r : Ed25519.SMALL_ORDER) {
            byte[] s = SIG1.clone();
            System.arraycopy(r, 0, s, 0, 32);
            assertFalse(Ed25519.verify(PUB1, MSG1, s));
        }
        byte[] s = SIG1.clone();
        System.arraycopy(hex("eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"), 0, s, 0, 32);
        assertFalse(Ed25519.verify(PUB1, MSG1, s));
    }

    /** Forgery only the KEY check refuses: identity key, R = base point B (5866..66), S = 1 ([1]B = B + [h]identity for any message). */
    static final byte[] KEY_ONLY_PUB = hex("0100000000000000000000000000000000000000000000000000000000000000");
    static final byte[] KEY_ONLY_SIG = hex("5866666666666666666666666666666666666666666666666666666666666666"
            + "0100000000000000000000000000000000000000000000000000000000000000");

    /** Forgery only the R check refuses: honest RFC 8032 test-1 key (PUB1, empty message), R = identity,
     *  S = h*a mod L with a = clamped SHA-512(seed)[0..31], h = SHA-512(R || PUB1) mod L
     *  (computed with Python from the public RFC seed 9d61b1...7f60; also in tools/tests/test_ota_sign.py). */
    static final byte[] R_ONLY_SIG = hex("0100000000000000000000000000000000000000000000000000000000000000"
            + "756cf9b1d6f0d7a979b9d2af3dc2bc1294ec7cb6daa20eaff534c024fc57920f");

    @Test
    public void forgeryOnlyTheKeyCheckRefuses() {
        assertTrue(Ed25519.pointOk(KEY_ONLY_SIG, 0));            // R = B passes the R check
        assertTrue(Ed25519.sOk(KEY_ONLY_SIG));                   // S = 1 < L
        assertFalse(Ed25519.pointOk(KEY_ONLY_PUB, 0));           // the key check is what refuses it
        for (byte[] m : new byte[][] {MSG1, MSG2, OtaFixtures.JSON}) {
            assertTrue("plain TweetNaCl accepts it", Ed25519.equationHolds(KEY_ONLY_PUB, m, KEY_ONLY_SIG));
            assertFalse(Ed25519.verify(KEY_ONLY_PUB, m, KEY_ONLY_SIG));
        }
    }

    @Test
    public void forgeryOnlyTheRCheckRefuses() {
        assertTrue(Ed25519.pointOk(PUB1, 0));                    // honest key passes the key check
        assertTrue(Ed25519.sOk(R_ONLY_SIG));                     // S < L
        assertFalse(Ed25519.pointOk(R_ONLY_SIG, 0));             // the R check is what refuses it
        assertTrue("plain TweetNaCl accepts it", Ed25519.equationHolds(PUB1, MSG1, R_ONLY_SIG));
        assertFalse(Ed25519.verify(PUB1, MSG1, R_ONLY_SIG));
    }

    @Test
    public void wrongLengthsRefused() {
        assertFalse(Ed25519.verify(PUB1, MSG1, java.util.Arrays.copyOf(SIG1, 63)));
        assertFalse(Ed25519.verify(PUB1, MSG1, java.util.Arrays.copyOf(SIG1, 65)));
        assertFalse(Ed25519.verify(java.util.Arrays.copyOf(PUB1, 31), MSG1, SIG1));
        assertFalse(Ed25519.verify(java.util.Arrays.copyOf(PUB1, 33), MSG1, SIG1));
        assertFalse(Ed25519.verify(null, MSG1, SIG1));
        assertFalse(Ed25519.verify(PUB1, null, SIG1));
        assertFalse(Ed25519.verify(PUB1, MSG1, null));
    }
}
