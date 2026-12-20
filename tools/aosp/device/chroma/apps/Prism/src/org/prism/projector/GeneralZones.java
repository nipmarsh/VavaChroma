package org.prism.projector;

import android.content.Context;
import android.icu.text.TimeZoneFormat;
import android.icu.text.TimeZoneNames;
import android.text.BidiFormatter;
import android.text.TextDirectionHeuristics;
import android.text.TextUtils;
import android.view.View;

import org.prism.projector.core.GeneralTimeZoneSession;

import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * The rows of VAVA's time zone list (VAVA ZoneUtil, a copy of AOSP 9 SettingsLib ZoneGetter): for each zone of
 * {@link GeneralTimeZoneSession#ZONES} the name and the "GMT+08:00" text, in the UI locale. Name: for a zone of the
 * locale's country the ICU long name (daylight or standard, by the date), unless two zones of that country would get
 * the same long name; else the ICU exemplar city of the canonical zone id (the long name when there is none); the
 * GMT text when both are empty. Row 24 is VAVA's string shiqu_beijing.
 *
 * <p>VAVA's "zones of the country" come from libcore TimeZoneFinder (Android's tzlookup.xml); here from ICU's
 * canonical location zones of the country (public API), which hold the same canonical ids.
 */
final class GeneralZones {
    private GeneralZones() {}

    static final class Zone {
        String id;
        CharSequence name;
        CharSequence gmt;
    }

    static Zone[] list(Context c) {
        Locale locale = Locale.getDefault();
        TimeZoneNames names = TimeZoneNames.getInstance(locale);
        TimeZoneFormat format = TimeZoneFormat.getInstance(locale);
        Date now = new Date();
        Set<String> local = localZoneIds(locale);
        String[] ids = GeneralTimeZoneSession.ZONES;
        Zone[] z = new Zone[ids.length];
        for (int i = 0; i < ids.length; i++) {
            z[i] = new Zone();
            z[i].id = ids[i];
            z[i].gmt = gmtText(format, locale, TimeZone.getTimeZone(ids[i]), now);
        }
        boolean exemplar = useExemplarForLocalNames(z, local, names, now);
        for (int i = 0; i < ids.length; i++) {
            TimeZone tz = TimeZone.getTimeZone(ids[i]);
            CharSequence name = displayName(local, names, exemplar, tz, ids[i], now);
            z[i].name = TextUtils.isEmpty(name) ? z[i].gmt : name;
        }
        z[GeneralTimeZoneSession.BEIJING].name = c.getString(R.string.general_beijing);
        return z;
    }

    /** The GMT text of the zone in use, "" when it is not one of VAVA's zones (VAVA TimeFragment). */
    static CharSequence currentGmt() {
        String id = TimeZone.getDefault().getID();
        if (GeneralTimeZoneSession.indexOf(id) < 0) return "";
        Locale locale = Locale.getDefault();
        return gmtText(TimeZoneFormat.getInstance(locale), locale, TimeZone.getTimeZone(id), new Date());
    }

    private static Set<String> localZoneIds(Locale locale) {
        String country = locale.getCountry();
        if (TextUtils.isEmpty(country)) return Collections.emptySet();
        try {
            return new HashSet<>(android.icu.util.TimeZone.getAvailableIDs(
                    android.icu.util.TimeZone.SystemTimeZoneType.CANONICAL_LOCATION, country, null));
        } catch (RuntimeException e) {
            return Collections.emptySet();
        }
    }

    /** ZoneGetter.getGmtOffsetText, without the TTS spans: ICU's patterns, wrapped for the text direction. */
    static CharSequence gmtText(TimeZoneFormat f, Locale locale, TimeZone tz, Date now) {
        int offset = tz.getOffset(now.getTime());
        String text = GeneralTimeZoneSession.gmtText(f.getGMTPattern(),
                f.getGMTOffsetPattern(offset < 0 ? TimeZoneFormat.GMTOffsetPatternType.NEGATIVE_HM
                        : TimeZoneFormat.GMTOffsetPatternType.POSITIVE_HM),
                f.getGMTOffsetDigits(), offset);
        boolean rtl = TextUtils.getLayoutDirectionFromLocale(locale) == View.LAYOUT_DIRECTION_RTL;
        return BidiFormatter.getInstance().unicodeWrap(text, rtl ? TextDirectionHeuristics.RTL : TextDirectionHeuristics.LTR);
    }

    private static String longName(TimeZoneNames names, TimeZone tz, Date now) {
        TimeZoneNames.NameType type = tz.inDaylightTime(now) ? TimeZoneNames.NameType.LONG_DAYLIGHT
                : TimeZoneNames.NameType.LONG_STANDARD;
        return names.getDisplayName(tz.getID(), type, now.getTime());
    }

    private static boolean useExemplarForLocalNames(Zone[] z, Set<String> local, TimeZoneNames names, Date now) {
        Set<CharSequence> seen = new HashSet<>();
        for (Zone zone : z) {
            if (!local.contains(zone.id)) continue;
            CharSequence n = longName(names, TimeZone.getTimeZone(zone.id), now);
            if (n == null) n = zone.gmt;
            if (!seen.add(n)) return true;
        }
        return false;
    }

    private static CharSequence displayName(Set<String> local, TimeZoneNames names, boolean exemplar, TimeZone tz,
            String id, Date now) {
        if (local.contains(id) && !exemplar) return longName(names, tz, now);
        String canonical = android.icu.util.TimeZone.getCanonicalID(tz.getID());
        if (canonical == null) canonical = tz.getID();
        String name = names.getExemplarLocationName(canonical);
        if (name == null || name.isEmpty()) name = longName(names, tz, now);
        return name;
    }
}
