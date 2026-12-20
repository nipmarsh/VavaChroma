package org.prism.projector.core;

/**
 * The {@link HeatLock} shared by the screens' threads.
 * <ul>
 * <li>Changes ({@link #onTemperatures}, {@link #reset}, {@link #onSignal}) and {@link #whileOpen} hold the lock, so
 *     no reading can change it between the last check and a light command: whileOpen runs its body (the send) with
 *     the lock held.</li>
 * <li>{@link #view} never waits: it returns the immutable copy published under the lock after each change, so the
 *     UI thread (50 ms tick, status page) is never blocked by a send in progress.</li>
 * </ul>
 * HardwareGuard makes the changes on its worker thread (readings jump the queue), the one that also sends.
 */
public final class HeatGate {
    /** The body run under the lock: gets the lock's reason now (null when open). */
    public interface Body<T, E extends Exception> {
        T run(String lockSource) throws E;
    }

    private final HeatLock lock = new HeatLock();
    private final CommandPacer.Clock clock;
    private volatile HeatLock.View view;

    public HeatGate(CommandPacer.Clock clock) {
        this.clock = clock;
        synchronized (lock) {
            view = lock.view();
        }
    }

    public void onTemperatures(int cw, int dmd, int red, int green, int blue, int env, long nowMs) {
        synchronized (lock) {
            lock.onTemperatures(cw, dmd, red, green, blue, env, nowMs);
            view = lock.view();
        }
    }

    public void reset() {
        synchronized (lock) {
            lock.reset();
            view = lock.view();
        }
    }

    public void onSignal(boolean warningActive) {
        synchronized (lock) {
            lock.onSignal(warningActive);
            view = lock.view();
        }
    }

    /** Any thread, never blocks: the state as of the last change. */
    public HeatLock.View view() {
        return view;
    }

    /** Runs {@code body} with the lock held and its reason now (null when open); no change can come in between. */
    public <T, E extends Exception> T whileOpen(Body<T, E> body) throws E {
        synchronized (lock) {
            return body.run(lock.source(clock.nowMs()));
        }
    }
}
