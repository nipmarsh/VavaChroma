package org.prism.projector.core;

/**
 * The signed {@code ota.json} of a release. Only one byte layout is accepted, the canonical one; the C helper
 * (tools/ota/ota-manifest.c, manifest_parse) applies exactly the same rules, so both sides read a manifest the same
 * way or both refuse it:
 * <ul>
 * <li>at most 64 KiB, ASCII only, LF line ends; first line "{", last line "}", the file ends with "}\n";</li>
 * <li>one {@code "key": value} line per key, in the fixed order of {@link #KEYS}, "," after every line but the
 *     last; no missing, extra or repeated keys, no spaces other than the one after the colon;</li>
 * <li>strings: 1..cap printable ASCII (0x20..0x7e) without '"' or '\' (no escapes); version at most 31 chars,
 *     notes_url 255, file names 127; file names have no '/', no "..", no leading '.';</li>
 * <li>integers: digits only (no sign), no leading zero except "0"; format/serial/min_serial fit an int,
 *     sizes a long;</li>
 * <li>*_sha256: exactly 64 lowercase hex digits; format must be 1.</li>
 * </ul>
 * Value rules (sizes, names, serial order) are {@link OtaPolicy}'s.
 */
public final class OtaManifest {
    /** Same cap as C (OTA_JSON_MAX). A canonical manifest is about 1.5 KiB at most; the memory bound that
     *  matters is the downloader's own read limit, applied before these bytes exist. */
    public static final int JSON_MAX = 64 * 1024;

    /** One image entry (system or boot). */
    public static final class Image {
        public final String file;
        public final long gzSize;
        public final String gzSha256;
        public final long size;
        public final String sha256;

        Image(String file, long gzSize, String gzSha256, long size, String sha256) {
            this.file = file;
            this.gzSize = gzSize;
            this.gzSha256 = gzSha256;
            this.size = size;
            this.sha256 = sha256;
        }
    }

    public final int format, serial, minSerial;
    public final String version, notesUrl;
    public final Image system, boot;
    public final String applyFile;
    public final long applySize;
    public final String applySha256;

    private static final int INT = 0, LONG = 1, STR = 2, HEX = 3, NAME = 4;

    /** The canonical key order, with each value's type and, for strings, the most characters allowed. */
    static final String[] KEYS = {
        "format", "version", "serial", "min_serial", "notes_url",
        "system_file", "system_gz_size", "system_gz_sha256", "system_size", "system_sha256",
        // boot entry: same place as the BOOT ENTRY block in ota-manifest.c
        "boot_file", "boot_gz_size", "boot_gz_sha256", "boot_size", "boot_sha256",
        "apply_file", "apply_size", "apply_sha256",
    };
    private static final int[] TYPES = {
        INT, STR, INT, INT, STR,
        NAME, LONG, HEX, LONG, HEX,
        NAME, LONG, HEX, LONG, HEX,
        NAME, LONG, HEX,
    };
    private static final int[] MAX_CHARS = {
        0, 31, 0, 0, 255,
        127, 0, 0, 0, 0,
        127, 0, 0, 0, 0,
        127, 0, 0,
    };

    private OtaManifest(Object[] v) {
        int k = 0;
        format = (Integer) v[k++];
        version = (String) v[k++];
        serial = (Integer) v[k++];
        minSerial = (Integer) v[k++];
        notesUrl = (String) v[k++];
        system = new Image((String) v[k++], (Long) v[k++], (String) v[k++], (Long) v[k++], (String) v[k++]);
        boot = new Image((String) v[k++], (Long) v[k++], (String) v[k++], (Long) v[k++], (String) v[k++]);
        applyFile = (String) v[k++];
        applySize = (Long) v[k++];
        applySha256 = (String) v[k];
    }

    /** Checks the signature first (strict Ed25519), then parses. SecurityException on a bad signature, whatever
     *  the bytes are; IllegalArgumentException when a correctly signed file is not canonical. */
    public static OtaManifest verified(byte[] json, byte[] sig, byte[] pub) {
        if (json == null || json.length > JSON_MAX || !Ed25519.verify(pub, json, sig)) {
            throw new SecurityException("ota.json: bad signature");
        }
        return parse(json);
    }

    /** Parses a canonical manifest; IllegalArgumentException on any deviation. */
    public static OtaManifest parse(byte[] json) {
        if (json == null || json.length > JSON_MAX || json.length < 4) throw bad("size");
        if (json[0] != '{' || json[1] != '\n') throw bad("first line");
        int p = 2, end = json.length;
        Object[] values = new Object[KEYS.length];
        for (int i = 0; i < KEYS.length; i++) {
            int nl = indexOf(json, (byte) '\n', p, end);
            if (nl < 0) throw bad("line " + KEYS[i]);
            String key = KEYS[i];
            int kn = key.length();
            if (nl - p < kn + 4 || json[p] != '"' || !regionIs(json, p + 1, key) || !regionIs(json, p + 1 + kn, "\": ")) {
                throw bad("key " + key);
            }
            int v = p + kn + 4, ve = nl;
            if (i + 1 < KEYS.length) {
                if (ve == v || json[ve - 1] != ',') throw bad("comma after " + key);
                ve--;
            }
            values[i] = value(i, json, v, ve);
            p = nl + 1;
        }
        if (end - p != 2 || json[p] != '}' || json[p + 1] != '\n') throw bad("last line");
        if ((Integer) values[0] != 1) throw bad("format");
        return new OtaManifest(values);
    }

    private static Object value(int i, byte[] b, int p, int end) {
        String key = KEYS[i];
        switch (TYPES[i]) {
            case INT:
                return (int) number(b, p, end, Integer.MAX_VALUE, key);
            case LONG:
                return number(b, p, end, Long.MAX_VALUE, key);
            default:
                break;
        }
        if (end - p < 2 || b[p] != '"' || b[end - 1] != '"') throw bad("string " + key);
        p++;
        end--;
        int n = end - p;
        StringBuilder s = new StringBuilder(n);
        if (TYPES[i] == HEX) {
            if (n != 64) throw bad("hex length " + key);
            for (int j = p; j < end; j++) {
                int c = b[j];
                if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) throw bad("hex " + key);
                s.append((char) c);
            }
            return s.toString();
        }
        if (n == 0 || n > MAX_CHARS[i]) throw bad("string length " + key);
        for (int j = p; j < end; j++) {
            int c = b[j] & 0xff;
            if (c < 0x20 || c > 0x7e || c == '"' || c == '\\') throw bad("character in " + key);
            s.append((char) c);
        }
        String str = s.toString();
        if (TYPES[i] == NAME && (str.charAt(0) == '.' || str.indexOf('/') >= 0 || str.contains(".."))) {
            throw bad("file name " + key);
        }
        return str;
    }

    /** Non-negative decimal, no sign, no leading zero, at most max. */
    private static long number(byte[] b, int p, int end, long max, String key) {
        if (p == end || (b[p] == '0' && end - p > 1)) throw bad("number " + key);
        long v = 0;
        for (; p < end; p++) {
            int c = b[p];
            if (c < '0' || c > '9') throw bad("number " + key);
            int d = c - '0';
            if (v > (max - d) / 10) throw bad("number too large " + key);
            v = v * 10 + d;
        }
        return v;
    }

    private static int indexOf(byte[] b, byte x, int from, int end) {
        for (int i = from; i < end; i++) if (b[i] == x) return i;
        return -1;
    }

    /** b[at..] starts with the ASCII text s (bounds-checked). */
    private static boolean regionIs(byte[] b, int at, String s) {
        if (at + s.length() > b.length) return false;
        for (int i = 0; i < s.length(); i++) if (b[at + i] != s.charAt(i)) return false;
        return true;
    }

    private static IllegalArgumentException bad(String what) {
        return new IllegalArgumentException("ota.json not canonical: " + what);
    }
}
