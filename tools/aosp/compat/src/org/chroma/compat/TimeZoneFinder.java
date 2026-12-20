package org.chroma.compat;

import android.timezone.CountryTimeZones;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Android 9 libcore.util.TimeZoneFinder, gone in Android 13. VAVA's setup wizard and Settings use
 * it on their time zone page (the wizard crashed and started over). Only the calls they make.
 */
public final class TimeZoneFinder {
    private static final TimeZoneFinder INSTANCE = new TimeZoneFinder();

    private TimeZoneFinder() {}

    public static TimeZoneFinder getInstance() { return INSTANCE; }

    /** Time zone ids in use in a country now; null for an unknown country, like Android 9. */
    public List<String> lookupTimeZoneIdsByCountry(String countryIso) {
        CountryTimeZones zones = android.timezone.TimeZoneFinder.getInstance()
                .lookupCountryTimeZones(countryIso);
        if (zones == null) return null;
        List<String> ids = new ArrayList<>();
        for (CountryTimeZones.TimeZoneMapping m
                : zones.getEffectiveTimeZoneMappingsAt(System.currentTimeMillis())) {
            ids.add(m.getTimeZoneId());
        }
        return Collections.unmodifiableList(ids);
    }
}
