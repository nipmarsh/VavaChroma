package org.prism.projector.core;

/**
 * One photo delete at a time: a second Delete pressed before the first worker result arrives would delete the same
 * path again, fail and show "delete failed" after a success. Main thread only.
 */
public final class MediaDeleteGate {
    private boolean running;

    /** True when this delete may start; false while another one is still running. */
    public boolean begin(String path) {
        if (running) return false;
        running = true;
        return true;
    }

    /** The running delete has its result. */
    public void end() {
        running = false;
    }
}
