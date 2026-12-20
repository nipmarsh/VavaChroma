package org.prism.projector.core;

/**
 * General > Time Settings > Time Zone Setting (VAVA TimeZoneFragment). The list is VAVA's res/xml/time_zones.xml
 * (resource 0x7f140002, read by ZoneUtil.readTimezonesToDisplay), in its order; row 24 (Asia/Hong_Kong) shows
 * VAVA's string shiqu_beijing instead of the zone name. The check mark and first focus are on the zone in use
 * (TimeZone.getDefault). OK sets the system time zone (AlarmManager.setTimeZone). Nothing is written on open or
 * Back; {@link #undo()} sets the zone in use at open again.
 *
 * <p>{@link #gmtText} is VAVA's (AOSP 9 ZoneGetter's) "GMT+08:00" text, built from ICU's patterns for the UI locale.
 */
public final class GeneralTimeZoneSession {
    public static final String[] ZONES = {
        "Pacific/Kwajalein", "Pacific/Midway", "US/Hawaii", "US/Alaska", "America/Los_Angeles", "America/Denver",
        "America/Chicago", "America/New_York", "America/Santiago", "America/Sao_Paulo", "Atlantic/South_Georgia",
        "Atlantic/Cape_Verde", "Europe/London", "Europe/Lisbon", "Europe/Rome", "Europe/Paris", "Europe/Madrid",
        "Europe/Berlin", "Africa/Cairo", "Asia/Riyadh", "Europe/Bucharest", "Indian/Maldives", "Asia/Dhaka",
        "Asia/Jakarta", "Asia/Hong_Kong", "Asia/Tokyo", "Asia/Seoul", "Australia/Sydney", "Pacific/Noumea",
        "Pacific/Auckland",
    };
    /** The row whose label is VAVA's shiqu_beijing ("Bei Jing"). */
    public static final int BEIJING = 24;

    /** Sets the system time zone; false when refused. */
    public interface Setter {
        boolean set(String id);
    }

    private final Setter setter;
    private String opened;

    public GeneralTimeZoneSession(Setter setter) {
        this.setter = setter;
    }

    /** Remembers the zone in use (for undo); returns its row, -1 when it is not in VAVA's list. */
    public int open(String currentId) {
        opened = currentId;
        return indexOf(currentId);
    }

    public static int indexOf(String id) {
        for (int i = 0; i < ZONES.length; i++) if (ZONES[i].equals(id)) return i;
        return -1;
    }

    public String opened() {
        return opened;
    }

    public boolean choose(int position) {
        return position >= 0 && position < ZONES.length && setter.set(ZONES[position]);
    }

    /** Only the zones of VAVA's list (the test hook's clamp). */
    public boolean chooseId(String id) {
        return choose(indexOf(id));
    }

    public boolean undo() {
        return opened != null && setter.set(opened);
    }

    /**
     * The GMT offset text as AOSP 9 ZoneGetter.getGmtOffsetText (VAVA's ZoneUtil copy), without the bidi wrap and the
     * TTS spans: {@code gmtPattern} is ICU TimeZoneFormat.getGMTPattern ("GMT{0}"), {@code offsetPattern}
     * getGMTOffsetPattern(POSITIVE_HM or NEGATIVE_HM by the sign, e.g. "+HH:mm"), {@code digits} getGMTOffsetDigits
     * (the locale's ten digits).
     */
    public static String gmtText(String gmtPattern, String offsetPattern, String digits, int offsetMillis) {
        StringBuilder b = new StringBuilder();
        int at = gmtPattern == null ? -1 : gmtPattern.indexOf("{0}");
        String prefix = at < 0 ? "GMT" : gmtPattern.substring(0, at);
        String suffix = at < 0 ? "" : gmtPattern.substring(at + 3);
        b.append(prefix);
        long minutes = Math.abs((long) offsetMillis) / 60000L;
        int hours = (int) (minutes / 60), rest = (int) (minutes % 60);
        for (int i = 0; i < offsetPattern.length(); i++) {
            char c = offsetPattern.charAt(i);
            if (c == 'H' || c == 'm') {
                int n = 1;
                if (i + 1 < offsetPattern.length() && offsetPattern.charAt(i + 1) == c) {
                    n = 2;
                    i++;
                }
                b.append(digits(c == 'H' ? hours : rest, n, digits));
            } else {
                b.append(c);
            }
        }
        b.append(suffix);
        return b.toString();
    }

    /** ZoneGetter.formatDigits: the tens digit only when >= 10 or two digits are asked for. */
    static String digits(int input, int minDigits, String digits) {
        StringBuilder b = new StringBuilder(2);
        if (input >= 10 || minDigits == 2) b.append(digits.charAt((input / 10) % 10));
        b.append(digits.charAt(input % 10));
        return b.toString();
    }
}
