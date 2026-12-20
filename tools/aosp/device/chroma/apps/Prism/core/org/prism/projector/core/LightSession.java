package org.prism.projector.core;

/**
 * The timing of the light screen's writes, as VAVA's:
 * <ul>
 * <li>the brightness slider sends live, so the picture dims or brightens while it moves (user 2026-12-20): a move
 *     is sent at once when no light write went out in the last {@link #SLIDER_DELAY_MS}, otherwise when that time
 *     is over; a newer move replaces the waiting one. So at most one write per 150 ms: the projector answers OK
 *     in about 65 ms, and with VAVA's 500 ms the light trailed the key (user 2026-12-20: "dims, but late");</li>
 * <li>OK on a mode tile sends at once (VAVA LSMBottomFragment.onOptionClick), even for the mode in use.</li>
 * </ul>
 * Every change is refused while the heat lock is on, and a waiting light write is dropped the moment it locks
 * ({@link CommandPacer#drop}{@code ("generalStrCmd")}), so nothing reaches the laser while it is hot.
 * The payload sent is a request {@code int[] {model, brightness}} with brightness {@link LightPlan#STORED} for a
 * mode; {@link LightPlan#of} turns it into Settings writes and one table row. Never a current value.
 * <p>Start-up hold: a press refused only because the lock is {@link HeatLock#starting starting} (no hot reading,
 * just not yet enough cool readings) is held, the newest one only, and goes the normal way the moment the lock
 * opens, if that is within {@link #START_HOLD_MS} of the first held press; otherwise (or as soon as the lock is no
 * longer only starting) it is refused, and {@link #tick} says so once.
 * Not thread-safe: the UI looper only, with {@link #tick} driven by a timer.
 */
public final class LightSession {
    public static final int SLIDER_DELAY_MS = 150;
    public static final long START_HOLD_MS = 20000;     // the lock is still checked when the held press is sent

    public interface Sender {
        void send(int model, int brightness);
    }

    private final CommandPacer pacer;
    private final CommandPacer.Clock clock;
    private boolean wasLocked = true;
    private int[] held;                  // a press held while the lock is starting, or null
    private long heldUntil;
    private boolean sentBefore;          // a light write went out
    private long lastSentMs;             // and when

    public LightSession(CommandPacer.Clock clock, Sender sender) {
        this.clock = clock;
        this.pacer = new CommandPacer(clock, c -> {
            int[] r = (int[]) c.payload;
            sentBefore = true;
            lastSentMs = clock.nowMs();
            sender.send(r[0], r[1]);
        });
    }

    /** The slider moved to {@code brightness} (1..10). False when refused (heat lock). */
    public boolean slide(int brightness, boolean locked) {
        return slide(brightness, locked, false);
    }

    /** As {@link #slide(int, boolean)}; {@code starting}: the lock is only starting, the press may be held. */
    public boolean slide(int brightness, boolean locked, boolean starting) {
        if (brightness < LightPlan.MIN || brightness > LightPlan.MAX) {
            throw new IllegalArgumentException("slider brightness " + brightness);
        }
        return press(new int[] {LightPresets.MODEL_CUSTOM, brightness}, locked, starting);
    }

    /** OK on mode tile {@code model} (0..2). False when refused (heat lock). */
    public boolean chooseMode(int model, boolean locked) {
        return chooseMode(model, locked, false);
    }

    /** As {@link #chooseMode(int, boolean)}; {@code starting}: the lock is only starting, the press may be held. */
    public boolean chooseMode(int model, boolean locked, boolean starting) {
        if (!LightPlan.valid(model, LightPlan.STORED)) throw new IllegalArgumentException("light model " + model);
        return press(new int[] {model, LightPlan.STORED}, locked, starting);
    }

    private boolean press(int[] request, boolean locked, boolean starting) {
        lock(locked);
        if (locked) {
            if (!starting) {
                held = null;
                return false;
            }
            if (held == null) heldUntil = clock.nowMs() + START_HOLD_MS;
            held = request;              // the newest press only
            return true;
        }
        held = null;
        offer(request);
        return true;
    }

    private void offer(int[] request) {
        int delay = 0;
        if (request[1] != LightPlan.STORED && sentBefore) {
            long due = lastSentMs + SLIDER_DELAY_MS - clock.nowMs();
            delay = (int) Math.max(0, Math.min(SLIDER_DELAY_MS, due));
        }
        pacer.offer(CommandPacer.Command.of(CommandPacer.KIND_STR_CMD, request), delay);
    }

    /** A press is held for the lock to open. */
    public boolean holding() {
        return held != null;
    }

    /** Tells the session the heat lock state. Returns true when it just locked and a waiting write was dropped. */
    public boolean lock(boolean locked) {
        boolean dropped = false;
        if (locked && !wasLocked && pacer.waiting() > 0) {
            pacer.drop(CommandPacer.KIND_STR_CMD);
            dropped = true;
        } else if (locked) {
            pacer.drop(CommandPacer.KIND_STR_CMD);       // never send while locked, whatever the history
        }
        wasLocked = locked;
        return dropped;
    }

    /** Timer: sends a waiting write once it is due, never while locked. */
    public void tick(boolean locked) {
        tick(locked, false);
    }

    /**
     * Timer, with the start-up hold: a held press goes the normal way once unlocked; it is refused when the hold
     * time is over or the lock is no longer only starting. Returns true exactly when a held press was refused.
     */
    public boolean tick(boolean locked, boolean starting) {
        boolean refused = false;
        if (held != null) {
            if (!locked) {
                int[] r = held;
                held = null;
                offer(r);
            } else if (!starting || clock.nowMs() >= heldUntil) {
                held = null;
                refused = true;
            }
        }
        lock(locked);
        if (!locked) pacer.tick();
        return refused;
    }

    /** Writes waiting (0 or 1). */
    public int waiting() {
        return pacer.waiting();
    }
}
