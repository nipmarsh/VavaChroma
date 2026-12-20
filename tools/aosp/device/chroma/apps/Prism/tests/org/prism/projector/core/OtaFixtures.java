package org.prism.projector.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Signed manifest fixture made with a throwaway test key: {@code tools/ota/ota-sign keygen} in a temp dir, one
 * {@code sign}, then the private half was deleted. Byte for byte the same as FIXTURE_PUB / FIXTURE_SIG /
 * FIXTURE_FIELDS in tools/tests/test_chroma_ota.py, so the C helper and Prism are tested on the same signed file.
 * Never a real release key.
 */
final class OtaFixtures {
    private OtaFixtures() {}

    static final byte[] PUB = Ed25519.hex("ad61f49981d519ac04a07947da04bfe53a223345bc2b7841910607d0c2e42509");
    static final byte[] SIG = Ed25519.hex(
            "fc1772796f23abfb71e7f53b39af3640cf43b0a8de540c8d094b724ff3fbb5c7"
            + "cd6a15b88de9bff861ed7a4c26430f9da97ec175b69c7ed50e285d0053f62e07");

    /** key, value as written in the file (strings with their quotes). Canonical order. */
    static final String[][] FIELDS = {
        {"format", "1"},
        {"version", "\"1.1.0\""},
        {"serial", "2"},
        {"min_serial", "1"},
        {"notes_url", "\"https://github.com/nipmarsh/VavaChroma/releases/download/v1.1.0/notes.txt\""},
        {"system_file", "\"system-1.1.0.img.gz\""},
        {"system_gz_size", "812345678"},
        {"system_gz_sha256", "\"0d892be8a7b01cba49b6e92616fdedeb0a3352feb3642b1910cfb29759885e04\""},
        {"system_size", "1887436800"},
        {"system_sha256", "\"bbc5e661e106c6dcd8dc6dd186454c2fcba3c710fb4d8e71a60c93eaf077f073\""},
        {"boot_file", "\"boot-1.1.0.img.gz\""},
        {"boot_gz_size", "9876543"},
        {"boot_gz_sha256", "\"b3a1f6c7d21f7e920a5399085bb7e7e30d14e200478a1f957c1e04055b4a4689\""},
        {"boot_size", "16777216"},
        {"boot_sha256", "\"4509beb0ab401d71fa4a5cd94a55c9a74f13332776ae4019c5bfc4c2005157ff\""},
        {"apply_file", "\"ota-apply-1.1.0.bin\""},
        {"apply_size", "20512"},
        {"apply_sha256", "\"97a5e41b45ddd2b2381046e77ccfa5c45d3553b81b66aeba7ed5c460c660f93f\""},
    };

    static final byte[] JSON = canonical(fields());

    static List<String[]> fields() {
        List<String[]> l = new ArrayList<>();
        for (String[] f : FIELDS) l.add(f.clone());
        return l;
    }

    /** Same as canonical() in test_chroma_ota.py. */
    static byte[] canonical(List<String[]> fields) {
        StringBuilder s = new StringBuilder("{\n");
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) s.append(",\n");
            s.append('"').append(fields.get(i)[0]).append("\": ").append(fields.get(i)[1]);
        }
        return s.append("\n}\n").toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** The fixture with the value of one key replaced (raw text, strings with quotes). */
    static byte[] with(String key, String raw) {
        List<String[]> l = fields();
        boolean found = false;
        for (String[] f : l) if (f[0].equals(key)) { f[1] = raw; found = true; }
        if (!found) throw new IllegalArgumentException(key + " " + Arrays.toString(FIELDS));
        return canonical(l);
    }

    static String str(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }
}
