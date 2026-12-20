package org.prism.projector.core;

/**
 * Reads SmcService's reply to {@code AT+Temperature?}, which MonitorService asks for every 5 s and SmcService sends
 * to every event client (event what=0, general info), for example
 * {@code AT+Temperature#NtcCw1:65,NtcBlueLaser1:59,NtcRedLaser1:34,NtcGreenLaser1:38,NtcEnv1:22,NtcDmd1:42}.
 *
 * <p>Format as VAVA reads it (SmcService MonitorService.decode / decodeValue / decodeTemperature): "AT" before
 * the '+', the command name before '#', then comma-separated {@code name:value} fields in any order. The result
 * is in VAVA's order {cw, dmd, red, green, blue, env} (NtcCw1, NtcDmd1, NtcRedLaser1, NtcGreenLaser1,
 * NtcBlueLaser1, NtcEnv1), the order {@link HeatLock#onTemperatures} takes.
 *
 * <p>Differences from VAVA, all on the safe side: a missing or unparsable field is {@link #INVALID} (negative, so
 * HeatLock treats it as a sensor error), where VAVA keeps its previous value; NtcDmd1 keeps all its digits where
 * VAVA keeps only two characters (100 would be 10 there); decimals are cut to whole degrees where VAVA's
 * parseInt would throw. VAVA's own -99 (sensor error) passes through unchanged.
 */
public final class TemperatureReply {
    private TemperatureReply() {}

    /** Value of a missing or unparsable sensor field: negative, a sensor error for HeatLock. */
    public static final int INVALID = -1000;

    /** Field names in VAVA's order: index i of the result is FIELDS[i]. */
    public static final String[] FIELDS = {
        "NtcCw1", "NtcDmd1", "NtcRedLaser1", "NtcGreenLaser1", "NtcBlueLaser1", "NtcEnv1"
    };

    /** Short names for logs and the status page, same order. */
    public static final String[] NAMES = {"cw", "dmd", "red", "green", "blue", "env"};

    private static final String HEAD = "AT+Temperature";

    /** True when {@code reply} is an AT+Temperature reply (with or without a body). */
    public static boolean isTemperatureReply(String reply) {
        if (reply == null) return false;
        String s = reply.trim();
        return s.equals(HEAD) || s.startsWith(HEAD + "#");
    }

    /**
     * The six temperatures in VAVA's order, or null when {@code reply} is not an AT+Temperature reply.
     * Any field missing or unparsable is {@link #INVALID}.
     */
    public static int[] parse(String reply) {
        if (!isTemperatureReply(reply)) return null;
        int[] out = new int[FIELDS.length];
        java.util.Arrays.fill(out, INVALID);
        String s = reply.trim();
        int hash = s.indexOf('#');
        if (hash < 0) return out;
        for (String field : s.substring(hash + 1).split(",")) {
            int colon = field.indexOf(':');
            if (colon < 0) continue;
            String name = field.substring(0, colon).trim();
            for (int i = 0; i < FIELDS.length; i++) {
                if (FIELDS[i].equals(name)) out[i] = value(field.substring(colon + 1).trim());
            }
        }
        return out;
    }

    /** Whole degrees from "-?digits[.digits]", else INVALID. */
    private static int value(String v) {
        int i = 0, n = v.length();
        boolean neg = false;
        if (i < n && (v.charAt(i) == '-' || v.charAt(i) == '+')) {
            neg = v.charAt(i) == '-';
            i++;
        }
        int start = i;
        long x = 0;
        while (i < n && Character.isDigit(v.charAt(i))) {
            x = x * 10 + (v.charAt(i) - '0');
            if (x > 10000) return INVALID;     // no sensor reads this; also stops overflow
            i++;
        }
        if (i == start) return INVALID;
        if (i < n) {
            if (v.charAt(i) != '.') return INVALID;
            for (i++; i < n; i++) {
                if (!Character.isDigit(v.charAt(i))) return INVALID;
            }
        }
        return (int) (neg ? -x : x);
    }

    /** "cw:65,dmd:42,red:34,green:38,blue:59,env:22" (INVALID shown as "?"), for logs and the check script. */
    public static String format(int[] t) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < NAMES.length; i++) {
            if (i > 0) b.append(',');
            b.append(NAMES[i]).append(':');
            if (t == null || i >= t.length || t[i] == INVALID) b.append('?');
            else b.append(t[i]);
        }
        return b.toString();
    }
}
