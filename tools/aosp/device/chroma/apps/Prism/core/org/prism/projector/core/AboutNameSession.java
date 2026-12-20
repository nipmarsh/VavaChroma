package org.prism.projector.core;

import java.nio.charset.StandardCharsets;

/**
 * The device name screen of About (VAVA's MachineNameFragment): reads the stored name when the screen opens, turns what
 * the user typed into the value to store (or nothing), and remembers the opening value so the test hook can undo.
 *
 * <p>VAVA stores the typed text as it is when it is not empty (Settings.Global device_name and the Bluetooth name),
 * and does nothing for an empty field. Ours does the same, with the value clamped: control characters (a line break
 * in a name) are dropped and the name is cut to {@link #MAX_BYTES} UTF-8 bytes, the longest name Bluetooth accepts. A
 * field with only blanks counts as empty.
 */
public final class AboutNameSession {
    /** Bluetooth's name limit (248 bytes of UTF-8 plus the terminator). */
    public static final int MAX_BYTES = 248;

    private String opening = "";
    private boolean openingSet;        // false: the setting did not exist when the screen opened
    private boolean opened;

    /** The screen opened and read the stored name ({@code null} or empty: no name stored). */
    public void open(String stored) {
        opened = true;
        openingSet = stored != null && !stored.isEmpty();
        opening = openingSet ? stored : "";
    }

    /** The value to store for what was typed, or null when nothing is to be written (empty field). */
    public static String valueFor(String typed) {
        if (typed == null) {
            return null;
        }
        String v = clamp(typed);
        return v.trim().isEmpty() ? null : v;
    }

    /** The typed text without control characters, cut to MAX_BYTES bytes at a character boundary. */
    public static String clamp(String typed) {
        StringBuilder b = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < typed.length(); ) {
            int cp = typed.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isISOControl(cp)) {
                continue;
            }
            String s = new String(Character.toChars(cp));
            int n = s.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + n > MAX_BYTES) {
                break;
            }
            b.append(s);
            bytes += n;
        }
        return b.toString();
    }

    /** True once open() was called, so there is something to undo to. */
    public boolean hasUndo() {
        return opened;
    }

    /** The value the setting had when the screen opened; null means "not stored" (the undo clears it). */
    public String undoValue() {
        return openingSet ? opening : null;
    }
}
