package org.prism.projector.core;

import java.util.ArrayDeque;

/**
 * What the focus screen sends and how it counts, for one opening of the screen (UI thread, not thread-safe).
 *
 * <p>VAVA's screen (GFSettings ElectricFocusFragment.onKeyDown) sends one {@code setMotorFocus} per key-down event
 * of Left/Right, auto-repeats of a held key included, with no throttle of its own. The call is made synchronously on
 * its UI thread, so the input system hands it the next key event only after the call returned: there is never more
 * than one call in flight and no repeat is made while one is. Here the call runs on the guard's worker, so the
 * same limit is kept by hand:
 * <ul>
 * <li>one step per key-down event, through a {@link CommandPacer} (kind {@link #KIND}); at most one step in flight
 *     and at most one waiting (the pacer keeps only the newest of a kind);</li>
 * <li>a key repeat that arrives while a step is in flight or waiting is dropped (VAVA's input system would not have
 *     made it yet); a new press while busy waits as that one step (replacing a waiting one).</li>
 * </ul>
 * So a held key never sends more calls than VAVA's screen does for the same hold.
 *
 * <p>Direction: {@code +1} = Right key = VAVA's {@code parameters_right} (1,2,1), {@code -1} = Left key =
 * {@code parameters_left} (1,1,1). {@link #net()} is the sum of the directions of the calls that returned since the
 * screen opened; {@link #calls()} counts every call made (returned or failed).
 *
 * <p>Test hook: {@link #hookSteps(int)} ({@code -HOOK_MAX..HOOK_MAX}) and {@link #hookUndo()} (the opposite of the net
 * steps, at most HOOK_MAX per request: the rest only through more undo requests), sent one by one through the same
 * pacer; requests wait their turn; keys are ignored while one runs. A request while the screen is stopped is logged
 * and ignored.
 */
public final class FocusSession {
    public static final String KIND = "motorFocus";
    public static final int HOOK_MAX = 20;

    /** android.view.KeyEvent codes, spelled out so this class needs no Android (same as {@link FocusStep}). */
    public static final int KEYCODE_DPAD_LEFT = FocusStep.KEYCODE_DPAD_LEFT;
    public static final int KEYCODE_DPAD_RIGHT = FocusStep.KEYCODE_DPAD_RIGHT;

    /** Where steps and log lines go. */
    public interface Out {
        /** Make one call: {@code dir} +1/-1, {@code n} the number this call will have (calls since open + 1). The
         *  caller reports the end with {@link #onResult}. */
        void send(int dir, int n, boolean fromHook);

        void log(String line);
    }

    private static final int UNDO = Integer.MIN_VALUE;

    private final Out out;
    private final CommandPacer pacer;
    private final ArrayDeque<Integer> hooks = new ArrayDeque<>();
    private boolean inFlight;
    private boolean stopped;
    private int net;
    private int calls;
    private int planDir;        // the running hook request: direction and steps still to send
    private int planLeft;
    private int planSent;
    private int sendingDir;
    private boolean sendingHook;

    public FocusSession(CommandPacer.Clock clock, Out out) {
        this.out = out;
        this.pacer = new CommandPacer(clock, this::dispatch);
    }

    /** +1 for Right, -1 for Left, 0 for any other key. */
    public static int direction(int keyCode) {
        return keyCode == KEYCODE_DPAD_RIGHT ? 1 : keyCode == KEYCODE_DPAD_LEFT ? -1 : 0;
    }

    /** The key a direction stands for (the guard sends {@link FocusStep#forKey} of it). */
    public static int keyCode(int dir) {
        return dir > 0 ? KEYCODE_DPAD_RIGHT : KEYCODE_DPAD_LEFT;
    }

    public static boolean validHookSteps(int n) {
        return n >= -HOOK_MAX && n <= HOOK_MAX;
    }

    public int net() {
        return net;
    }

    public int calls() {
        return calls;
    }

    public boolean inFlight() {
        return inFlight;
    }

    /** A hook request is running or waiting. */
    public boolean hookBusy() {
        return planLeft > 0 || !hooks.isEmpty();
    }

    /**
     * A Left/Right key-down (repeatCount = KeyEvent.getRepeatCount()). Returns true when a step was offered.
     * Ignored while a hook request runs or after {@link #stop}.
     */
    public boolean onKeyDown(int keyCode, int repeatCount) {
        int dir = direction(keyCode);
        if (dir == 0 || stopped || hookBusy()) return false;
        boolean busy = inFlight || pacer.waiting() > 0;
        if (repeatCount > 0 && busy) return false;        // VAVA's input system would not have made this repeat yet
        pacer.offer(CommandPacer.Command.of(KIND, dir));   // a new press while busy: the one waiting step
        pump();
        return true;
    }

    /** Test hook: n steps (sign = direction), one by one. Out of range or 0: logged, nothing sent. */
    public void hookSteps(int n) {
        if (stopped) {
            out.log("focus hook ignored: screen stopped");
            return;
        }
        if (!validHookSteps(n)) {
            out.log("focus hook steps=" + n + " refused: not in -" + HOOK_MAX + ".." + HOOK_MAX);
            return;
        }
        hooks.add(n);
        nextHook();
    }

    /** Test hook: send the opposite of the net steps since the screen opened (worked out when its turn comes). */
    public void hookUndo() {
        if (stopped) {
            out.log("focus hook ignored: screen stopped");
            return;
        }
        hooks.add(UNDO);
        nextHook();
    }

    /** The call started by {@link Out#send} ended: {@code called} = it reached the binder (counted), {@code ok} = it returned. */
    public void onResult(boolean called, boolean ok) {
        if (!inFlight) return;
        inFlight = false;
        if (called) calls++;
        if (ok) net += sendingDir;
        if (sendingHook && planLeft > 0) {
            if (ok) {
                planLeft--;
                planSent++;
                if (planLeft == 0) {
                    out.log("focus hook done sent=" + planSent + " net=" + net + " calls=" + calls);
                } else if (!stopped) {
                    pacer.offer(CommandPacer.Command.of(KIND, planDir));
                }
            } else {
                planLeft = 0;
                out.log("focus hook stopped: step failed, sent=" + planSent + " net=" + net + " calls=" + calls);
            }
        }
        pump();
        nextHook();
    }

    /** The screen leaves (Back, or another window in front): nothing more is sent; a step in flight still ends. */
    public void stop(String why) {
        if (stopped) return;
        stopped = true;
        pacer.drop(KIND);
        if (planLeft > 0 || !hooks.isEmpty()) {
            out.log("focus hook stopped: " + why + ", sent=" + planSent + " net=" + net + " calls=" + calls
                    + " (" + hooks.size() + " request(s) not started)");
        }
        planLeft = 0;
        hooks.clear();
    }

    /** Back to accepting keys and hook requests after {@link #stop} (the screen is in front again). Counts are kept. */
    public void resume() {
        stopped = false;
    }

    private void nextHook() {
        if (stopped || inFlight || pacer.waiting() > 0 || planLeft > 0) return;
        Integer h = hooks.poll();
        if (h == null) return;
        int n;
        if (h == UNDO) {
            n = -net;
            if (n == 0) {
                out.log("focus hook undo: nothing to undo (net 0, calls " + calls + ")");
                nextHook();
                return;
            }
            if (Math.abs(n) > HOOK_MAX) {
                int capped = n > 0 ? HOOK_MAX : -HOOK_MAX;
                out.log("focus hook undo: capped " + capped + " of " + n);
                n = capped;
            }
            out.log("focus hook undo: steps=" + n + " (net " + net + ")");
        } else {
            n = h;
            if (n == 0) {
                out.log("focus hook steps=0: nothing to send");
                nextHook();
                return;
            }
            out.log("focus hook steps=" + n + " (net " + net + ")");
        }
        planDir = n > 0 ? 1 : -1;
        planLeft = Math.abs(n);
        planSent = 0;
        pacer.offer(CommandPacer.Command.of(KIND, planDir));
        pump();
    }

    private void pump() {
        if (inFlight || stopped) return;
        pacer.tick();
    }

    private void dispatch(CommandPacer.Command c) {
        inFlight = true;
        sendingDir = (Integer) c.payload;
        sendingHook = planLeft > 0;
        out.send(sendingDir, calls + 1, sendingHook);
    }
}
