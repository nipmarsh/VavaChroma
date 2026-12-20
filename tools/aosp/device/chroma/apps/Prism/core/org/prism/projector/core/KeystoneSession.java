package org.prism.projector.core;

import java.util.ArrayList;
import java.util.List;

/**
 * What the keystone screen sends, for one opening of the screen (UI thread, not thread-safe). It makes exactly the
 * calls VAVA's keystone screen makes (GFSettings TCPresent / TCorrectionFragment), never more:
 * <ul>
 * <li>open: one {@code setTrapzoidCorrection(STARTUP=0, read)} with the setting just read, unchanged; the screen opens
 *     with the top-left point in "direction mode" (VAVA's onDefaultState);</li>
 * <li>an arrow key in direction mode (at most one per {@link #THROTTLE_MS}, VAVA's own key throttle): one
 *     {@code SET=3} with the current setting where only the moved coordinate (and CoordinatesIndex = that coordinate)
 *     changed; everything else, MiddleX/Y included, passes through as read. Step 1 on a new key, 5 when the same key
 *     comes again before its key-up (a held key), as VAVA's setStepValue;</li>
 * <li>OK in direction mode: the point is kept: 100 ms, then {@code SAVE=5} with the current setting;</li>
 * <li>Back in direction mode, and leaving the screen: VAVA's backToPreviousState: {@code SET} of a new setting built
 *     from the kept values (CoordinatesIndex 0, MiddleX/Y 0), 100 ms, {@code SAVE} of it;</li>
 * <li>closing: {@code TERMINATE=1} with the current setting;</li>
 * <li>the Reset button: VAVA's resetConfig: {@code SET} of all zeros, 100 ms, {@code SAVE} of all zeros (one
 *     {@link #RESET} request, which the guard sends as those two calls), then direction mode on the top-left point.</li>
 * </ul>
 * A moved value is limited by {@link KeystoneLimits#clamp} and, for the Y pairs of {@link KeystoneLimits#SPAN_PAIRS},
 * by {@link KeystoneLimits#spanOk} (the move is shortened to fit; at a limit nothing is sent). Values read from the
 * projector are never "corrected": only the moved coordinate is limited.
 *
 * <p>Writes go out one at a time (the next only after the previous one ended), through a {@link CommandPacer} of
 * kind {@link CommandPacer#KIND_TRAPEZOID} (100 ms after each call); a SAVE waits {@link #SAVE_DELAY_MS} more, as
 * VAVA's Thread.sleep(100). A key SET that is still waiting is replaced by the newer one (it carries the whole
 * setting), so a held key never sends more than VAVA's screen.
 *
 * <p>Setting arrays have 19 ints in parcel order: CoordinatesIndex, then coordinates 0..17 (see {@link KeystoneLimits}).
 */
public final class KeystoneSession {
    /** The first argument of setTrapzoidCorrection (TCPresent's constants). */
    public static final int STARTUP = 0, TERMINATE = 1, SET = 3, SAVE = 5;
    /** Not a call: VAVA's reset (SET zeros, 100 ms, SAVE zeros), sent by the guard as one request. */
    public static final int RESET = -1;
    /** Not a call to the hardware: a getTrapzoidCorrection read-back (test hook only). */
    public static final int READ = -2;

    public static final int THROTTLE_MS = 100;
    public static final int SAVE_DELAY_MS = 100;
    public static final int STEP = 1, STEP_HELD = 5;

    /** android.view.KeyEvent codes, spelled out so this class needs no Android. */
    public static final int KEYCODE_DPAD_UP = 19, KEYCODE_DPAD_DOWN = 20, KEYCODE_DPAD_LEFT = 21, KEYCODE_DPAD_RIGHT = 22;

    /** VAVA's 8 points (left_1, center_1, right_1, left_2, right_2, left_3, center_2, right_3): X coordinate; Y = X + 1. */
    public static final int[] POINT_X = {0, 2, 4, 6, 10, 12, 14, 16};
    public static final String[] POINT_NAMES = {"TopLeft", "TopMiddle", "TopRight", "LeftMiddle", "RightMiddle",
        "BottomLeft", "BottomMiddle", "BottomRight"};
    public static final int SIZE = 19;

    /** One request to the guard. {@code coordinate} = the moved one (0..17), or -1 for a whole setting. */
    public static class Write {
        public final int mode;
        public final int coordinate;
        public final int[] values;
        public final String why;
        final boolean fromKey;

        Write(int mode, int coordinate, int[] values, String why, boolean fromKey) {
            this.mode = mode;
            this.coordinate = coordinate;
            this.values = values == null ? null : values.clone();
            this.why = why;
            this.fromKey = fromKey;
        }
    }

    /**
     * Image > Reset's keystone steps, exactly VAVA's ConfirmWindow.resetProjector (GFSettings smali lines 340-344):
     * STARTUP (0) with the setting just read, SET (3) of all zeros, TERMINATE (1) of all zeros. No SAVE, no sleep.
     * {@code read} = getTrapzoidCorrection's 19 values (null or wrong size: no steps, VAVA's try block would end
     * there). Not the keystone screen's own Reset (TCPresent.resetConfig, {@link #RESET}).
     */
    public static Write[] imageResetSteps(int[] read) {
        if (read == null || read.length != SIZE) return new Write[0];
        int[] zeros = new int[SIZE];
        return new Write[] {
            new Write(STARTUP, -1, read, "image reset", false),
            new Write(SET, -1, zeros, "image reset", false),
            new Write(TERMINATE, -1, zeros, "image reset", false),
        };
    }

    public interface Out {
        /** Make the call; report the end with {@link #onResult} (and {@link #onRead} for a READ). */
        void send(Write w);

        /** Call {@link #tick} again in about this many ms. */
        void wakeIn(int ms);

        void log(String line);
    }

    /**
     * Blocking calls on the caller's thread, for VAVA's onPause (backToPreviousState runs on VAVA's main thread:
     * SET, Thread.sleep(100), SAVE, and the screen waits for them).
     */
    public interface Blocking {
        /** Makes the call and returns when it ended; true = ok. */
        boolean call(Write w);

        void sleep(int ms);
    }

    private final CommandPacer.Clock clock;
    private final Out out;
    private final CommandPacer pacer;
    private final List<Write> pending = new ArrayList<>();
    private boolean inFlight;
    private boolean handed;          // the head of pending is in the pacer
    private boolean opened, closed;

    private int[] values;            // the setting as last sent (or read)
    private int[] kept;              // VAVA's initialValue: the kept X/Y of the 8 points (whole array, only points used)
    private boolean direction;       // VAVA's isDirectionMode
    private int point;               // focused point 0..7, -1 = the Reset button
    private int oldKey;
    private long lastKeyMs = Long.MIN_VALUE / 2;
    private String hookOp;           // a hook request running: its name, for the done line
    private long lastSentAt = Long.MIN_VALUE / 2;   // when the last call was made (pacer or blocking)
    private long notBefore = Long.MIN_VALUE / 2;    // after a blocking leave: no call before this

    public KeystoneSession(CommandPacer.Clock clock, Out out) {
        this.clock = clock;
        this.out = out;
        this.pacer = new CommandPacer(clock, c -> dispatch((Write) c.payload));
    }

    // -----------------------------------------------------------------------------------------------------------
    // Rules (also used by the guard before each call)
    // -----------------------------------------------------------------------------------------------------------

    /** Lowest / highest allowed value of a coordinate. */
    public static int low(int coordinate) {
        return KeystoneLimits.clamp(coordinate, Integer.MIN_VALUE);
    }

    public static int high(int coordinate) {
        return KeystoneLimits.clamp(coordinate, Integer.MAX_VALUE);
    }

    /**
     * Why a call may not go out, or null when it may. {@code read} = the setting last read from the projector (or
     * null). For a moved coordinate (0..17): it must be a coordinate VAVA moves, its value inside the limits and its
     * Y pairs within the span; the other values pass through. For a whole setting (coordinate -1): each value must be
     * inside the limits or equal to the value read (MiddleX/Y: 0 or the value read), each Y pair within the span or as
     * read. So values read are never refused, and nothing else outside VAVA's limits is ever sent.
     */
    public static String refusal(int mode, int coordinate, int[] v, int[] read) {
        if (mode != STARTUP && mode != TERMINATE && mode != SET && mode != SAVE) return "not one of VAVA's modes 0, 1, 3, 5";
        if (v == null || v.length != SIZE) return "not a setting of " + SIZE + " values";
        if (read != null && read.length != SIZE) read = null;
        if (coordinate >= 0) {
            if (mode != SET) return "a moved coordinate goes with SET only";
            if (coordinate >= KeystoneLimits.COORDINATES || coordinate == 8 || coordinate == 9) {
                return "coordinate " + coordinate + " is not moved by VAVA's screen";
            }
            if (v[0] != coordinate) return "CoordinatesIndex " + v[0] + " is not the moved coordinate " + coordinate;
            int x = v[coordinate + 1];
            if (x != KeystoneLimits.clamp(coordinate, x)) return "coordinate " + coordinate + "=" + x + " outside " + low(coordinate) + ".." + high(coordinate);
            for (int[] p : KeystoneLimits.SPAN_PAIRS) {
                if ((p[0] == coordinate || p[1] == coordinate) && !KeystoneLimits.spanOk(v[p[0] + 1], v[p[1] + 1])) {
                    return "span " + p[0] + "/" + p[1] + " = " + (v[p[0] + 1] - v[p[1] + 1]) + " over " + KeystoneLimits.MAX_SPAN;
                }
            }
            return null;
        }
        if (coordinate != -1) return "coordinate " + coordinate + " is not 0..17 or -1";
        for (int c = 0; c < KeystoneLimits.COORDINATES; c++) {
            int x = v[c + 1];
            boolean asRead = read != null && read[c + 1] == x;
            if (c == 8 || c == 9) {
                if (x != 0 && !asRead) return "middle coordinate " + c + "=" + x + " is neither 0 nor the value read";
            } else if (x != KeystoneLimits.clamp(c, x) && !asRead) {
                return "coordinate " + c + "=" + x + " outside " + low(c) + ".." + high(c) + " and not the value read";
            }
        }
        for (int[] p : KeystoneLimits.SPAN_PAIRS) {
            int u = v[p[0] + 1], l = v[p[1] + 1];
            boolean asRead = read != null && read[p[0] + 1] == u && read[p[1] + 1] == l;
            if (!KeystoneLimits.spanOk(u, l) && !asRead) return "span " + p[0] + "/" + p[1] + " = " + (u - l) + " over " + KeystoneLimits.MAX_SPAN;
        }
        return null;
    }

    /** The coordinate an arrow key moves on a point, and the sign: {coordinate, -1|+1}; null for another key. */
    public static int[] move(int point, int keyCode) {
        if (point < 0 || point >= POINT_X.length) return null;
        int x = POINT_X[point];
        switch (keyCode) {
            case KEYCODE_DPAD_UP: return new int[] {x + 1, -1};
            case KEYCODE_DPAD_DOWN: return new int[] {x + 1, 1};
            case KEYCODE_DPAD_LEFT: return new int[] {x, -1};
            case KEYCODE_DPAD_RIGHT: return new int[] {x, 1};
            default: return null;
        }
    }

    /**
     * The value a move of {@code step} in direction {@code sign} gives coordinate {@code c} of setting {@code v}: limited
     * to the coordinate's range and shortened until its Y pairs fit the span. Equal to the current value when nothing
     * can move (then nothing is sent). A value read outside the range only moves back into it.
     */
    public static int target(int[] v, int c, int sign, int step) {
        int cur = v[c + 1];
        int t = KeystoneLimits.clamp(c, cur + sign * step);
        if (sign > 0 ? t <= cur : t >= cur) return cur;
        int[] w = v.clone();
        while (t != cur) {
            w[c + 1] = t;
            if (spansOk(w, c)) return t;
            t -= sign;
        }
        return cur;
    }

    private static boolean spansOk(int[] v, int c) {
        for (int[] p : KeystoneLimits.SPAN_PAIRS) {
            if ((p[0] == c || p[1] == c) && !KeystoneLimits.spanOk(v[p[0] + 1], v[p[1] + 1])) return false;
        }
        return true;
    }

    // -----------------------------------------------------------------------------------------------------------
    // State
    // -----------------------------------------------------------------------------------------------------------

    public boolean opened() {
        return opened;
    }

    public boolean directionMode() {
        return direction;
    }

    /** The point in direction mode or focused (0..7), -1 for the Reset button. */
    public int point() {
        return point;
    }

    /** The current setting (19 values). */
    public int[] values() {
        return values == null ? null : values.clone();
    }

    /** VAVA's updateState: the Reset button is usable when a kept point value is not 0. */
    public boolean resetEnabled() {
        if (kept == null) return false;
        for (int x : POINT_X) {
            if (kept[x + 1] != 0 || kept[x + 2] != 0) return true;
        }
        return false;
    }

    public boolean busy() {
        return inFlight || !pending.isEmpty();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Screen events
    // -----------------------------------------------------------------------------------------------------------

    /** The setting was read (getTrapzoidCorrection): STARTUP with it unchanged, direction mode on the top-left point. */
    public void open(int[] read) {
        if (opened || closed || read == null || read.length != SIZE) return;
        opened = true;
        values = read.clone();
        kept = read.clone();
        direction = true;
        point = 0;
        oldKey = 0;
        out.log("keystone screen opened, values " + join(values));
        queue(new Write(STARTUP, -1, values, "open", false), false);
    }

    /** The focus moved (not in direction mode): to point 0..7 or -1 (the Reset button). */
    public void focus(int p) {
        if (!direction) point = p;
    }

    /** OK on a point outside direction mode: direction mode on it (nothing sent). */
    public void enter(int p) {
        if (!opened || closed || p < 0 || p >= POINT_X.length) return;
        point = p;
        direction = true;
        oldKey = 0;
    }

    /**
     * An arrow key-down in direction mode. Returns true when it was taken (consumed), even when nothing was sent
     * (within {@link #THROTTLE_MS} of the previous one, or at a limit).
     */
    public boolean onKeyDown(int keyCode) {
        if (!opened || closed || !direction || move(point, keyCode) == null) return false;
        long now = clock.nowMs();
        if (now - lastKeyMs < THROTTLE_MS) return true;
        lastKeyMs = now;
        int step = keyCode == oldKey ? STEP_HELD : STEP;
        oldKey = keyCode;
        press(keyCode, step, false);
        return true;
    }

    /** VAVA's onKeyUp: the next press is a new one (step 1). */
    public void onKeyUp(int keyCode) {
        oldKey = 0;
    }

    private boolean press(int keyCode, int step, boolean hook) {
        int[] m = move(point, keyCode);
        int c = m[0];
        int t = target(values, c, m[1], step);
        if (t == values[c + 1]) {
            out.log("keystone key point=" + POINT_NAMES[point] + " key=" + keyName(keyCode) + " coordinate=" + c
                    + " value=" + t + ": at limit, nothing sent");
            return false;
        }
        values[c + 1] = t;
        values[0] = c;
        queue(new Write(SET, c, values, (hook ? "hook " : "") + "key " + keyName(keyCode) + " step " + step, true), false);
        return true;
    }

    /** OK in direction mode (VAVA's saveConfig): keep the point, SAVE after 100 ms, leave direction mode. */
    public boolean ok() {
        if (!opened || closed || !direction) return false;
        direction = false;
        int x = POINT_X[point];
        kept[x + 1] = values[x + 1];
        kept[x + 2] = values[x + 2];
        queue(new Write(SAVE, -1, values, "ok", false), true);
        return true;
    }

    /** Back: in direction mode, VAVA's backToPreviousState and true (the screen stays); otherwise false (it closes). */
    public boolean back() {
        if (!opened || closed || !direction) return false;
        direction = false;
        previous("back");
        return true;
    }

    /**
     * The screen goes to the background (VAVA's onPause, TCorrectionFragment.smali:971-980): backToPreviousState,
     * whatever the mode, made on the caller's thread and waited for as VAVA's: SET, 100 ms, SAVE. Writes still
     * waiting are dropped first (VAVA had made them already, its calls are synchronous; the leave values replace
     * them); a waiting READ (a hook request) is kept and runs afterwards. A call in flight ends first (the guard's
     * worker is serial). The 100 ms gap is kept before the SET and after the SAVE. A failed SET: no SAVE.
     */
    public void leave(Blocking b) {
        if (!opened || closed) return;
        boolean readWaiting = false;
        int dropped = 0;
        if (handed) {
            pacer.drop(CommandPacer.KIND_TRAPEZOID);
            handed = false;
        }
        for (Write w : pending) {
            if (w.mode == READ) readWaiting = true; else dropped++;
        }
        pending.clear();
        values = previousValues();
        out.log("keystone leave: SET + SAVE of the kept values, waiting for both (VAVA's onPause)"
                + (dropped > 0 ? "; " + dropped + " waiting write(s) replaced" : ""));
        long wait = Math.max(lastSentAt + CommandPacer.GAP_MS, notBefore) - clock.nowMs();
        if (wait > 0) b.sleep((int) wait);
        lastSentAt = clock.nowMs();
        boolean ok = b.call(new Write(SET, -1, values, "leave", false));
        if (ok) {
            b.sleep(SAVE_DELAY_MS);
            lastSentAt = clock.nowMs();
            ok = b.call(new Write(SAVE, -1, values, "leave", false));
        } else {
            out.log("keystone stopped: leave SET failed, SAVE not sent");
        }
        notBefore = lastSentAt + CommandPacer.GAP_MS;
        if (readWaiting) pending.add(new Write(READ, -1, values, "hook " + hookOp, false));
        pump();
    }

    /** The screen closes for good (VAVA's onDestroyView): TERMINATE with the current setting; nothing after it. */
    public void close() {
        if (closed) return;
        if (opened) queue(new Write(TERMINATE, -1, values, "close", false), false);
        closed = true;
    }

    /** The Reset button (VAVA's resetConfig): all zeros, kept as zeros, direction mode on the top-left point. */
    public boolean reset() {
        if (!opened || closed || !resetEnabled()) return false;
        values = new int[SIZE];
        kept = new int[SIZE];
        direction = true;
        point = 0;
        oldKey = 0;
        queue(new Write(RESET, -1, values, "reset", false), false);
        return true;
    }

    /** VAVA's backToPreviousState setting: a new TrapezoidSetting from initialValue (CoordinatesIndex, Middle 0). */
    private int[] previousValues() {
        int[] v = new int[SIZE];
        for (int x : POINT_X) {
            v[x + 1] = kept[x + 1];
            v[x + 2] = kept[x + 2];
        }
        return v;
    }

    private void previous(String why) {
        values = previousValues();
        queue(new Write(SET, -1, values, why, false), false);
        queue(new Write(SAVE, -1, values, why, false), true);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Test hook (through the .KeystoneHook alias only). Each request ends with a READ and a done line.
    // -----------------------------------------------------------------------------------------------------------

    /** Hook: set the whole setting (18 coordinates; CoordinatesIndex 0) as VAVA's backToPreviousState sends one: SET, 100 ms, SAVE. */
    public void hookSet(int[] coordinates) {
        if (!hookStart("set")) return;
        if (coordinates == null || coordinates.length != KeystoneLimits.COORDINATES) {
            hookEnd("refused: needs " + KeystoneLimits.COORDINATES + " values");
            return;
        }
        int[] v = new int[SIZE];
        System.arraycopy(coordinates, 0, v, 1, KeystoneLimits.COORDINATES);
        String why = refusal(SET, -1, v, values);
        if (why != null) {
            hookEnd("refused: " + why);
            return;
        }
        direction = false;
        values = v;
        kept = v.clone();
        out.log("keystone hook op=set values " + join(v));
        queue(new Write(SET, -1, values, "hook set", false), false);
        queue(new Write(SAVE, -1, values, "hook set", false), true);
        queueRead();
    }

    /** Hook: OK on point p, then {@code presses} separate presses (step 1 each) of the key, then OK (SAVE). */
    public void hookPress(int p, int keyCode, int presses) {
        if (!hookStart("press")) return;
        if (p < 0 || p >= POINT_X.length || move(p, keyCode) == null || presses < 1 || presses > 50) {
            hookEnd("refused: point 0..7, key up/down/left/right, presses 1..50");
            return;
        }
        if (direction && point != p) back();       // as a user would: leave the other point first
        enter(p);
        int sent = 0;
        for (int i = 0; i < presses; i++) {
            if (press(keyCode, STEP, true)) sent++;
        }
        out.log("keystone hook op=press point=" + POINT_NAMES[p] + " key=" + keyName(keyCode) + " presses=" + presses + " moved=" + sent);
        ok();
        queueRead();
    }

    /** Hook: the Reset button. */
    public void hookReset() {
        if (!hookStart("reset")) return;
        if (!resetEnabled()) {
            out.log("keystone hook op=reset: already all zero (VAVA's button is disabled), nothing sent");
        } else {
            reset();
        }
        queueRead();
    }

    /** Hook: read back only. */
    public void hookRead() {
        if (!hookStart("read")) return;
        queueRead();
    }

    /** A hook request that came while the screen is closing: logged, nothing done. */
    public void hookIgnoredClosing(String op) {
        out.log("keystone hook ignored: screen closing (op=" + op + ")");
    }

    private boolean hookStart(String op) {
        if (!opened || closed) {
            out.log("keystone hook op=" + op + " ignored: screen " + (closed ? "closed" : "not open"));
            return false;
        }
        if (hookOp != null) {
            out.log("keystone hook op=" + op + " refused: op=" + hookOp + " still running");
            return false;
        }
        hookOp = op;
        return true;
    }

    private void hookEnd(String result) {
        out.log("keystone hook done op=" + hookOp + " result=" + result);
        hookOp = null;
    }

    private void queueRead() {
        queue(new Write(READ, -1, values, "hook " + hookOp, false), false);
    }

    // -----------------------------------------------------------------------------------------------------------
    // Sending
    // -----------------------------------------------------------------------------------------------------------

    private void queue(Write w, boolean afterSaveDelay) {
        Write last = pending.isEmpty() ? null : pending.get(pending.size() - 1);
        boolean lastWaiting = last != null && !(handed && pending.size() == 1);
        if (w.fromKey && last != null && last.fromKey && lastWaiting) {
            pending.set(pending.size() - 1, w);           // the newer key SET replaces the waiting one
        } else {
            pending.add(afterSaveDelay ? new Delayed(w) : w);
        }
        pump();
    }

    /** A write that waits SAVE_DELAY_MS before it is handed to the pacer (VAVA's Thread.sleep(100) before SAVE). */
    private static final class Delayed extends Write {
        Delayed(Write w) {
            super(w.mode, w.coordinate, w.values, w.why, w.fromKey);
        }
    }

    /** Timer: hand the next write when its time came. */
    public void tick() {
        pump();
    }

    private void pump() {
        if (inFlight || pending.isEmpty()) return;
        if (!handed) {
            Write w = pending.get(0);
            int delay = w instanceof Delayed ? SAVE_DELAY_MS : 0;
            delay = (int) Math.max(delay, notBefore - clock.nowMs());
            pacer.offer(CommandPacer.Command.of(CommandPacer.KIND_TRAPEZOID, w), delay);
            handed = true;
        }
        pacer.tick();
        if (handed && !inFlight) out.wakeIn(10);
    }

    private void dispatch(Write w) {
        pending.remove(0);
        handed = false;
        inFlight = true;
        lastSentAt = clock.nowMs();
        out.send(w);
    }

    /**
     * The request handed to {@link Out#send} ended. {@code ok} false (refused or failed): the waiting writes are
     * dropped and the setting is read back (the screen then shows what the projector has).
     */
    public void onResult(boolean ok, String text) {
        if (!inFlight) return;
        inFlight = false;
        if (!ok) {
            out.log("keystone stopped: " + text + "; " + pending.size() + " waiting write(s) dropped, reading back");
            pending.clear();
            if (!closed) pending.add(new Write(READ, -1, values, "resync", false));
            else if (hookOp != null) hookEnd("failed: " + text + " (screen closed, no read-back)");
        }
        pump();
    }

    /** A READ ended: {@code read} = getTrapzoidCorrection (19 values) or null. */
    public void onRead(int[] read) {
        if (!inFlight) return;
        inFlight = false;
        if (hookOp != null) {
            boolean match = read != null && sameCoordinates(read, values);
            out.log("keystone hook done op=" + hookOp + " readback=" + join(read) + " expected=" + join(values)
                    + " match=" + (match ? "yes" : "no"));
            hookOp = null;
        }
        if (read != null && read.length == SIZE && !sameCoordinates(read, values)) {
            values = read.clone();            // the projector's state wins
        }
        pump();
    }

    /** Equal coordinates 0..17 (CoordinatesIndex is not compared). */
    public static boolean sameCoordinates(int[] a, int[] b) {
        if (a == null || b == null || a.length != SIZE || b.length != SIZE) return false;
        for (int i = 1; i < SIZE; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    public static String keyName(int keyCode) {
        switch (keyCode) {
            case KEYCODE_DPAD_UP: return "up";
            case KEYCODE_DPAD_DOWN: return "down";
            case KEYCODE_DPAD_LEFT: return "left";
            case KEYCODE_DPAD_RIGHT: return "right";
            default: return String.valueOf(keyCode);
        }
    }

    /** "up" etc. to a key code, -1 when unknown. */
    public static int keyCode(String name) {
        if (name == null) return -1;
        switch (name) {
            case "up": return KEYCODE_DPAD_UP;
            case "down": return KEYCODE_DPAD_DOWN;
            case "left": return KEYCODE_DPAD_LEFT;
            case "right": return KEYCODE_DPAD_RIGHT;
            default: return -1;
        }
    }

    public static String join(int[] v) {
        if (v == null) return "null";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            if (i > 0) b.append(',');
            b.append(v[i]);
        }
        return b.toString();
    }

    /** "a,b,c" to ints, null when malformed. */
    public static int[] parse(String s) {
        if (s == null) return null;
        String[] p = s.trim().split(",");
        int[] v = new int[p.length];
        try {
            for (int i = 0; i < p.length; i++) v[i] = Integer.parseInt(p[i].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        return v;
    }
}
