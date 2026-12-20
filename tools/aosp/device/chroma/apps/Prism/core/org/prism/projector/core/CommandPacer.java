package org.prism.projector.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Sends hardware commands one at a time, with a gap after the ones the projector needs time for. A held
 * remote key offers a command per key repeat; only the newest of each kind waits, so no backlog builds up.
 * Not thread-safe: call it from one thread (the UI looper), with {@link #tick()} driven by a timer.
 */
public final class CommandPacer {
    public interface Clock { long nowMs(); }

    public interface Sink { void send(Command c); }

    /** Kinds that need a pause after them. */
    public static final String KIND_STR_CMD = "generalStrCmd";
    public static final String KIND_TRAPEZOID = "trapezoid";
    public static final int GAP_MS = 100;

    public static final class Command {
        public final String kind;
        public final Object payload;
        public final int gapMs;

        public Command(String kind, Object payload, int gapMs) {
            this.kind = kind;
            this.payload = payload;
            this.gapMs = gapMs;
        }

        /** A command with the standard gap for its kind. */
        public static Command of(String kind, Object payload) {
            boolean slow = KIND_STR_CMD.equals(kind) || KIND_TRAPEZOID.equals(kind);
            return new Command(kind, payload, slow ? GAP_MS : 0);
        }
    }

    private static final class Waiting {
        Command command;
        long readyAt;
    }

    private final Clock clock;
    private final Sink sink;
    private final List<Waiting> queue = new ArrayList<>();
    private long nextAllowedAt;

    public CommandPacer(Clock clock, Sink sink) {
        this.clock = clock;
        this.sink = sink;
    }

    public boolean offer(Command c) {
        return offer(c, 0);
    }

    /**
     * Queues c to be sent no sooner than delayMs from now. Returns false when a command of the same kind was
     * already waiting: the newest replaces it (in the same place in the order, with the new delay).
     */
    public boolean offer(Command c, int delayMs) {
        long ready = clock.nowMs() + delayMs;
        for (Waiting w : queue) {
            if (w.command.kind.equals(c.kind)) {
                w.command = c;
                w.readyAt = ready;
                return false;
            }
        }
        Waiting w = new Waiting();
        w.command = c;
        w.readyAt = ready;
        queue.add(w);
        return true;
    }

    /** Sends at most one waiting command: the first that is ready, once the previous gap has passed. */
    public void tick() {
        long now = clock.nowMs();
        if (now < nextAllowedAt) return;
        for (int i = 0; i < queue.size(); i++) {
            Waiting w = queue.get(i);
            if (w.readyAt <= now) {
                queue.remove(i);
                nextAllowedAt = now + w.command.gapMs;
                sink.send(w.command);
                return;
            }
        }
    }

    /** Removes a waiting command of that kind (e.g. light commands when HeatLock locks). */
    public void drop(String kind) {
        for (int i = queue.size() - 1; i >= 0; i--) {
            if (queue.get(i).command.kind.equals(kind)) queue.remove(i);
        }
    }

    /** Number of commands waiting. */
    public int waiting() {
        return queue.size();
    }
}
