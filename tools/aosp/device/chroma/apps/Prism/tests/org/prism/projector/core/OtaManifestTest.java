package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.prism.projector.core.OtaFixtures.bytes;
import static org.prism.projector.core.OtaFixtures.str;

import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class OtaManifestTest {
    private static void refused(byte[] json, String why) {
        try {
            OtaManifest.parse(json);
            fail("accepted: " + why);
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    private static byte[] replace(String from, String to) {
        String s = str(OtaFixtures.JSON);
        if (!s.contains(from)) throw new AssertionError(from);
        return bytes(s.replace(from, to));
    }

    @Test
    public void parsesCanonical() {
        OtaManifest m = OtaManifest.parse(OtaFixtures.JSON);
        assertEquals(1, m.format);
        assertEquals("1.1.0", m.version);
        assertEquals(2, m.serial);
        assertEquals(1, m.minSerial);
        assertEquals("https://github.com/nipmarsh/VavaChroma/releases/download/v1.1.0/notes.txt", m.notesUrl);
        assertEquals("system-1.1.0.img.gz", m.system.file);
        assertEquals(812345678L, m.system.gzSize);
        assertEquals("0d892be8a7b01cba49b6e92616fdedeb0a3352feb3642b1910cfb29759885e04", m.system.gzSha256);
        assertEquals(1887436800L, m.system.size);
        assertEquals("bbc5e661e106c6dcd8dc6dd186454c2fcba3c710fb4d8e71a60c93eaf077f073", m.system.sha256);
        assertEquals("boot-1.1.0.img.gz", m.boot.file);
        assertEquals(9876543L, m.boot.gzSize);
        assertEquals("b3a1f6c7d21f7e920a5399085bb7e7e30d14e200478a1f957c1e04055b4a4689", m.boot.gzSha256);
        assertEquals(16777216L, m.boot.size);
        assertEquals("4509beb0ab401d71fa4a5cd94a55c9a74f13332776ae4019c5bfc4c2005157ff", m.boot.sha256);
        assertEquals("ota-apply-1.1.0.bin", m.applyFile);
        assertEquals(20512L, m.applySize);
        assertEquals("97a5e41b45ddd2b2381046e77ccfa5c45d3553b81b66aeba7ed5c460c660f93f", m.applySha256);
    }

    @Test
    public void verifiedParsesTheSignedFixture() {
        OtaManifest m = OtaManifest.verified(OtaFixtures.JSON, OtaFixtures.SIG, OtaFixtures.PUB);
        assertEquals(2, m.serial);
    }

    @Test
    public void rejectsReorderedKeys() {
        List<String[]> f = OtaFixtures.fields();
        Collections.swap(f, 0, 1);
        refused(OtaFixtures.canonical(f), "format/version swapped");
        f = OtaFixtures.fields();
        Collections.swap(f, 5, 10);
        refused(OtaFixtures.canonical(f), "system/boot file swapped");
    }

    @Test
    public void rejectsExtraKey() {
        List<String[]> f = OtaFixtures.fields();
        f.add(5, new String[] {"extra", "1"});
        refused(OtaFixtures.canonical(f), "extra key");
        f = OtaFixtures.fields();
        f.add(new String[] {"extra", "1"});
        refused(OtaFixtures.canonical(f), "extra key at end");
        f = OtaFixtures.fields();
        f.remove(f.size() - 1);
        refused(OtaFixtures.canonical(f), "missing key");
        f = OtaFixtures.fields();
        f.add(3, f.get(2).clone());
        refused(OtaFixtures.canonical(f), "repeated key");
    }

    @Test
    public void rejectsCrlf() {
        refused(bytes(str(OtaFixtures.JSON).replace("\n", "\r\n")), "CRLF");
        refused(replace("\n}\n", "\n}\r\n"), "CRLF on the last line");
    }

    @Test
    public void rejectsUppercaseHex() {
        refused(replace("0d892be8", "0D892BE8"), "uppercase hex");
        refused(OtaFixtures.with("apply_sha256", "\"" + "a".repeat(63) + "\""), "63 hex digits");
        refused(OtaFixtures.with("apply_sha256", "\"" + "a".repeat(65) + "\""), "65 hex digits");
        refused(OtaFixtures.with("apply_sha256", "\"" + "g".repeat(64) + "\""), "not hex");
    }

    @Test
    public void rejectsNegativeSize() {
        refused(replace("9876543", "-9876543"), "negative size");
        refused(replace("20512", "+20512"), "plus sign");
        refused(replace("20512", "020512"), "leading zero");
        refused(OtaFixtures.with("serial", "2147483648"), "serial past int");
        refused(OtaFixtures.with("apply_size", "9223372036854775808"), "size past long");
        refused(OtaFixtures.with("format", "2"), "format 2");
        refused(OtaFixtures.with("serial", "\"2\""), "quoted number");
        refused(OtaFixtures.with("apply_size", "2.0"), "decimal point");
    }

    @Test
    public void acceptsLimits() {
        OtaManifest m = OtaManifest.parse(OtaFixtures.with("serial", "2147483647"));
        assertEquals(Integer.MAX_VALUE, m.serial);
        m = OtaManifest.parse(OtaFixtures.with("apply_size", "9223372036854775807"));
        assertEquals(Long.MAX_VALUE, m.applySize);
        m = OtaManifest.parse(OtaFixtures.with("min_serial", "0"));
        assertEquals(0, m.minSerial);
        m = OtaManifest.parse(OtaFixtures.with("version", "\"" + "9".repeat(31) + "\""));
        assertEquals(31, m.version.length());
        OtaManifest.parse(OtaFixtures.with("notes_url", "\"" + "u".repeat(255) + "\""));
        OtaManifest.parse(OtaFixtures.with("system_file", "\"" + "s".repeat(127) + "\""));
    }

    @Test
    public void rejectsOtherLayouts() {
        refused(replace("\"serial\": 2", "\"serial\":2"), "no space");
        refused(replace("\"serial\": 2", "\"serial\":  2"), "two spaces");
        refused(replace("\"serial\": 2", " \"serial\": 2"), "indented");
        refused(replace("\"serial\": 2", "\t\"serial\": 2"), "tab");
        refused(replace("\"serial\": 2,", "\"serial\": 2 ,"), "space before comma");
        refused(replace("\"serial\": 2,", "\"serial\": 2, "), "trailing space");
        refused(replace("\"serial\": 2,\n", "\"serial\": 2,\n\n"), "blank line");
        refused(replace("\"\n}\n", "\",\n}\n"), "trailing comma");
        refused(replace("{\n", "{ \n"), "space after brace");
        refused(bytes(str(OtaFixtures.JSON) + "\n"), "bytes after the end");
        refused(bytes(str(OtaFixtures.JSON).substring(0, OtaFixtures.JSON.length - 1)), "no final LF");
        refused(replace("\"serial\"", "'serial'"), "single quotes");
        refused(new byte[0], "empty");
        refused(null, "null");
        refused(bytes("{\n}\n"), "no keys");
    }

    @Test
    public void rejectsBadStrings() {
        refused(OtaFixtures.with("version", "\"\""), "empty string");
        refused(OtaFixtures.with("version", "\"" + "9".repeat(32) + "\""), "version 32 chars");
        refused(OtaFixtures.with("notes_url", "\"" + "u".repeat(256) + "\""), "url 256 chars");
        refused(OtaFixtures.with("system_file", "\"" + "s".repeat(128) + "\""), "name 128 chars");
        refused(OtaFixtures.with("version", "\"1.1\\\"0\""), "escape");
        refused(OtaFixtures.with("version", "\"1.1\\u0030\""), "backslash");
        refused(OtaFixtures.with("version", "\"1.1.0é\""), "non-ASCII");
        refused(OtaFixtures.with("version", "\"1.1.0\u007f\""), "DEL");
        refused(OtaFixtures.with("version", "1.1.0"), "unquoted");
        refused(OtaFixtures.with("system_file", "\"../system-1.1.0.img.gz\""), "dot dot");
        refused(OtaFixtures.with("boot_file", "\"a/boot-1.1.0.img.gz\""), "slash");
        refused(OtaFixtures.with("apply_file", "\".ota-apply-1.1.0.bin\""), "leading dot");
        refused(OtaFixtures.with("apply_file", "\"ota-apply..bin\""), "dot dot inside");
    }

    @Test
    public void rejectsOver64KiB() {
        StringBuilder pad = new StringBuilder();
        while (pad.length() < 65536) pad.append(' ');
        refused(bytes(str(OtaFixtures.JSON) + pad), "over 64 KiB");
    }

    /** parse's own cap: refused for its size, before any layout rule looks at it. */
    @Test
    public void parseCapIsTheFirstRule() {
        byte[] big = new byte[OtaManifest.JSON_MAX + 1];
        System.arraycopy(OtaFixtures.JSON, 0, big, 0, OtaFixtures.JSON.length);
        try {
            OtaManifest.parse(big);
            fail("accepted");
        } catch (IllegalArgumentException e) {
            assertEquals("ota.json not canonical: size", e.getMessage());
        }
        byte[] edge = new byte[OtaManifest.JSON_MAX];
        System.arraycopy(OtaFixtures.JSON, 0, edge, 0, OtaFixtures.JSON.length);
        try {
            OtaManifest.parse(edge);
            fail("accepted");
        } catch (IllegalArgumentException e) {
            assertEquals("exactly 64 KiB passes the size rule", "ota.json not canonical: last line", e.getMessage());
        }
    }

    /** Validly signed messages of 'x' bytes, signed with the public RFC 8032 test-1 key (PUB1) by tools/ota/ota-sign. */
    private static final byte[] SIG_64KIB = Ed25519.hex(
            "3002b5b754c640b542bb0b5a18197b2edf3dc03e5b18f2ef8455e18d98f59758"
            + "3c72b345afba23d0d249543cec50b2a147d60960526f10f55192310d74722201");
    private static final byte[] SIG_64KIB_PLUS_1 = Ed25519.hex(
            "38143f1dc099c995879917837349fb40107c5231da45566ef953ff01c4802edd"
            + "141173f7c5b5a7ef788940ccf2bf8247d36f7a331a9b73dfea78781f36340e07");

    private static byte[] xs(int n) {
        byte[] b = new byte[n];
        java.util.Arrays.fill(b, (byte) 'x');
        return b;
    }

    /** verified's cap: a correctly signed file over 64 KiB is a bad signature (as C's ota_verify), not a parse error. */
    @Test
    public void verifiedCapCountsAsBadSignature() {
        byte[] big = xs(OtaManifest.JSON_MAX + 1);
        org.junit.Assert.assertTrue(Ed25519.verify(Ed25519Test.PUB1, big, SIG_64KIB_PLUS_1));
        try {
            OtaManifest.verified(big, SIG_64KIB_PLUS_1, Ed25519Test.PUB1);
            fail("accepted");
        } catch (SecurityException expected) {
            // ok
        }
        // exactly 64 KiB: the signature passes, then the parser refuses the content
        byte[] edge = xs(OtaManifest.JSON_MAX);
        try {
            OtaManifest.verified(edge, SIG_64KIB, Ed25519Test.PUB1);
            fail("accepted");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test(expected = SecurityException.class)
    public void verifiedThrowsOnBadSignature() {
        byte[] sig = OtaFixtures.SIG.clone();
        sig[5] ^= 1;
        OtaManifest.verified(OtaFixtures.JSON, sig, OtaFixtures.PUB);
    }

    @Test(expected = SecurityException.class)
    public void verifiedThrowsOnChangedJson() {
        OtaManifest.verified(OtaFixtures.with("serial", "3"), OtaFixtures.SIG, OtaFixtures.PUB);
    }

    @Test(expected = SecurityException.class)
    public void verifiedThrowsOnWrongKey() {
        OtaManifest.verified(OtaFixtures.JSON, OtaFixtures.SIG, Ed25519Test.PUB1);
    }

    @Test(expected = SecurityException.class)
    public void signatureCheckedBeforeParse() {
        OtaManifest.verified(bytes("garbage, not a manifest"), new byte[64], OtaFixtures.PUB);
    }

    @Test(expected = SecurityException.class)
    public void nullSignatureIsSecurityException() {
        OtaManifest.verified(OtaFixtures.JSON, null, OtaFixtures.PUB);
    }
}
