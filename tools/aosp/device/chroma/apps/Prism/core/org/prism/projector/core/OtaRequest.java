package org.prism.projector.core;

import java.nio.charset.StandardCharsets;

/**
 * The request file that goes with {@code sys.chroma.ota}: while SELinux is permissive any app can set the property, so
 * the root helper acts only when Prism first wrote {@code /data/chroma/ota/incoming/REQUEST} (Prism-owned folder,
 * mode 0600) holding exactly the command it then sets. Written atomically: {@code REQUEST.tmp}, then a rename.
 * The download service never counts or deletes these two files as download files.
 */
public final class OtaRequest {
    private OtaRequest() {
    }

    public static final String FILE = "REQUEST", TMP = "REQUEST.tmp";
    public static final String STAGE = "stage", APPLY = "apply", CLEAR = "clear";

    /** Whether {@code command} is one the helper takes. */
    public static boolean valid(String command) {
        return STAGE.equals(command) || APPLY.equals(command) || CLEAR.equals(command);
    }

    /** The file's bytes for {@code command}: the command and one line end ({@code "stage\n"}); null if not valid. */
    public static byte[] content(String command) {
        return valid(command) ? (command + "\n").getBytes(StandardCharsets.US_ASCII) : null;
    }

    /** The request file or its temp file (kept by the download's clean-ups, never counted as downloaded). */
    public static boolean isRequestFile(String name) {
        return FILE.equals(name) || TMP.equals(name);
    }
}
