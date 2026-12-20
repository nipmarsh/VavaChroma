package org.prism.projector.core;

/**
 * VAVA's Timed Screensaver picker (Personalization, TimingScreenSaverFragment): five choices, Close, 1, 2, 5 and
 * 10 minutes. Choosing one position {@code p} writes, in VAVA's order:
 * <ol>
 *   <li>Settings.Global {@code customer_screen_saver_timer} = p;</li>
 *   <li>Settings.System {@code screen_off_timeout} = {@link #TIME_MS}[p] (2147483647 = never for Close);</li>
 *   <li>the screensaver itself (Settings.Secure {@code screensaver_enabled}/{@code screensaver_components}): Close
 *       turns it off (no active dream, disabled) when it is enabled; any other choice enables it and makes every
 *       installed dream the active one in turn, so the last one in VAVA's order stays (and starts each dream's own
 *       settings screen, which VAVA does too).</li>
 * </ol>
 * Android 13 addition ({@link Store#keepAwake}, not VAVA's): the projector must never sleep, so it keeps
 * Global {@code stay_on_while_plugged_in}=7 (no screen timeout at all) unless a time is chosen. A time (1..4)
 * arms the dream first (the writes above), then lets the screen time out into it (stay-on 0, written last);
 * Close puts stay-on 7 back first, before anything else. chroma-smc.sh applies the same rule at power-on.
 * The position is read when the screen opens and clamped to 0..4 (VAVA would crash on a stored value outside it).
 * Nothing is written on open or Back. {@link #undo} puts back, to the raw values read on open, the four stored
 * values (index, timeout, dream enabled flag, dream components), writing only those that differ, with stay-on 7
 * first and the timed rule again last when the restored choice has a time.
 */
public final class PersonalizationTimedSession {
    public static final String KEY_INDEX = "customer_screen_saver_timer";
    public static final String KEY_TIMEOUT = "screen_off_timeout";
    /** VAVA's {@code screen_saver_time_values}. */
    private static final int[] TIME_MS = {2147483647, 60000, 120000, 300000, 600000};
    /** VAVA's {@code array_screen_saver_timer_menu}: 0 = the Close text, else minutes. */
    private static final int[] MINUTES = {0, 1, 2, 5, 10};
    /** VAVA's DEFAULT_DREAM_TIME_MS, the default of {@code screen_off_timeout}. */
    public static final int DEFAULT_TIMEOUT_MS = 0x1b7740;

    public interface Store {
        /** Global customer_screen_saver_timer, 0 when unset. */
        int readIndex();

        /** System screen_off_timeout, {@link #DEFAULT_TIMEOUT_MS} when unset. */
        int readTimeout();

        /** Secure screensaver_enabled as stored (null when unset). */
        String readDreamEnabled();

        /** Secure screensaver_components as stored (null when unset). */
        String readDreamComponents();

        boolean writeIndex(int index);

        boolean writeTimeout(int ms);

        /** VAVA's setScreenSaverState(on): see the class text. */
        boolean applyScreensaver(boolean on);

        /** Puts the two raw dream values back (null removes the key); true when both were stored. */
        boolean restoreDream(String enabled, String components);

        /**
         * The projector's never-sleep rule. {@code timed} false: Global stay_on_while_plugged_in=7 (the screen
         * never times out). {@code timed} true: only when a screensaver is enabled with an installed dream,
         * Secure screensaver_activate_on_sleep=1 (Android's own rule to start the dream; the framework patch also
         * never dozes or sleeps on a timeout), sleep_timeout and
         * attentive_timeout -1, then stay_on_while_plugged_in=0; without a dream, or on an image without the
         * framework's timeout guard (system property ro.chroma.timeout_guard != 1), it writes 7 as for false.
         * True when the writes were stored.
         */
        boolean keepAwake(boolean timed);
    }

    private final Store store;
    private boolean opened;
    private int openIndex;
    private int openTimeout;
    private String openDreamEnabled;
    private String openDreamComponents;
    private int index;

    public PersonalizationTimedSession(Store store) {
        this.store = store;
    }

    public static int count() {
        return TIME_MS.length;
    }

    public static int clampIndex(int p) {
        return Math.max(0, Math.min(TIME_MS.length - 1, p));
    }

    public static boolean isValidIndex(int p) {
        return p >= 0 && p < TIME_MS.length;
    }

    /** Screen-off time for a position (clamped). */
    public static int timeMs(int p) {
        return TIME_MS[clampIndex(p)];
    }

    /** Minutes for a position (clamped); 0 for Close. */
    public static int minutes(int p) {
        return MINUTES[clampIndex(p)];
    }

    /** Reads the four stored values; writes nothing. Returns the (clamped) position. */
    public int open() {
        openIndex = store.readIndex();
        openTimeout = store.readTimeout();
        openDreamEnabled = store.readDreamEnabled();
        openDreamComponents = store.readDreamComponents();
        index = clampIndex(openIndex);
        opened = true;
        return index;
    }

    /** Reads the stored position again for the display (clamped); undo's baseline stays as read on open. */
    public int refresh() {
        index = clampIndex(store.readIndex());
        return index;
    }

    public boolean isOpen() {
        return opened;
    }

    /** The position carrying the check mark. */
    public int index() {
        return index;
    }

    public int openIndex() {
        return openIndex;
    }

    public int openTimeout() {
        return openTimeout;
    }

    /** A stored (raw) choice that has a time: 1..4. Anything else means never, as in chroma-smc.sh. */
    public static boolean isTimed(int rawIndex) {
        return rawIndex >= 1 && rawIndex < TIME_MS.length;
    }

    /**
     * OK on a position: VAVA's three writes in order, with the never-sleep rule around them (Close: stay-on
     * first; a time: stay-on last, once the dream is armed). The check follows when every write was stored.
     */
    public boolean choose(int position) {
        if (!opened) return false;
        int p = clampIndex(position);
        boolean ok = true;
        if (p == 0) ok &= store.keepAwake(false);
        ok &= store.writeIndex(p);
        ok &= store.writeTimeout(TIME_MS[p]);
        ok &= store.applyScreensaver(p != 0);
        if (p != 0) ok &= store.keepAwake(true);
        if (ok) index = p;
        return ok;
    }

    /**
     * Back to the raw values read on open; each is written only when it differs from what is stored now (or all,
     * when {@code force}). True when every needed write was stored.
     */
    public boolean undo(boolean force) {
        if (!opened) return true;
        boolean idx = force || store.readIndex() != openIndex;
        boolean timeout = force || store.readTimeout() != openTimeout;
        boolean dream = force || differs(store.readDreamEnabled(), openDreamEnabled)
                || differs(store.readDreamComponents(), openDreamComponents);
        if (!idx && !timeout && !dream) return true;
        boolean ok = store.keepAwake(false);                    // never sleep while the values move
        if (idx) ok &= store.writeIndex(openIndex);
        if (timeout) ok &= store.writeTimeout(openTimeout);
        if (dream) ok &= store.restoreDream(openDreamEnabled, openDreamComponents);
        if (isTimed(openIndex)) ok &= store.keepAwake(true);    // checks the restored dream itself
        if (ok) index = clampIndex(openIndex);
        return ok;
    }

    private static boolean differs(String a, String b) {
        return a == null ? b != null : !a.equals(b);
    }
}
