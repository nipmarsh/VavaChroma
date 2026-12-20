package org.prism.projector.core;

/** Plain rules of the setup's Network step: when it moves on by itself, and how an address field is typed. */
public final class SetupNetworkRules {
    /** Pause after a connection made while the step is open, before moving on. */
    public static final long ADVANCE_MS = 1500;
    /** The Wi-Fi list is scanned this often while the step shows. */
    public static final long SCAN_MS = 5000;

    private SetupNetworkRules() {
    }

    /**
     * Watches "connected" (link up with an IPv4 address). {@link #update} is true once, when a connection is made
     * after the step opened; a network that was already connected when the step opened does not move it on.
     */
    public static final class Watch {
        private boolean last;
        private boolean fired;

        public Watch(boolean connectedAtOpen) {
            last = connectedAtOpen;
        }

        /** The new state; true = start the 1500 ms countdown (never twice). */
        public boolean update(boolean connected) {
            boolean made = connected && !last && !fired;
            last = connected;
            if (made) fired = true;
            return made;
        }

        /** The last state given to {@link #update}. */
        public boolean connected() {
            return last;
        }

        /** The state fell back: a later connection counts again. */
        public void lost() {
            fired = false;
        }
    }

    /** A join that was asked for shows "Connecting" until it connects, fails (disabled) or times out. */
    public static final long CONNECT_MS = 30000;

    /** What a network write does here: done, skipped in a sample look, or logged only in a dry run. */
    public enum Guard { WRITE, SAMPLE, DRY }

    /** Every write path of the step asks this first: only WRITE may touch the network. */
    public static Guard guard(boolean sample, boolean dryRun) {
        return sample ? Guard.SAMPLE : dryRun ? Guard.DRY : Guard.WRITE;
    }

    /**
     * Whether a join we asked for still shows "Connecting": only while the system has not connected it and has not
     * disabled it (wrong password, authentication failure) as Settings shows.
     */
    public static boolean stillConnecting(boolean asked, NetworkWifiSession.ApState s) {
        return asked && (s == NetworkWifiSession.ApState.NONE || s == NetworkWifiSession.ApState.SAVED
                || s == NetworkWifiSession.ApState.CONNECTING);
    }

    /** The button reads "Next" while connected, else "Skip". */
    public static boolean nextLabel(boolean connected) {
        return connected;
    }

    /** One typed digit in an octet (0..255): a fresh field starts over, a full or too large one starts over too. */
    public static String type(String current, boolean fresh, int digit) {
        if (digit < 0 || digit > 9) return current;
        if (fresh || current == null || current.isEmpty()) return Integer.toString(digit);
        String n = current + digit;
        if (n.length() > 3 || Integer.parseInt(n) > 255) return Integer.toString(digit);
        return Integer.toString(Integer.parseInt(n));
    }

    /** Up/Down on an octet: wraps 255 to 0. */
    public static int step(int value, int delta) {
        return ((value + delta) % 256 + 256) % 256;
    }

    /** The octets of a dotted address; zeros for anything not an IPv4 address. */
    public static int[] octets(String ip) {
        int[] o = new int[4];
        if (ip == null) return o;
        String[] p = ip.split("\\.");
        if (p.length != 4) return o;
        try {
            for (int i = 0; i < 4; i++) {
                int v = Integer.parseInt(p[i].trim());
                if (v < 0 || v > 255) return new int[4];
                o[i] = v;
            }
        } catch (NumberFormatException e) {
            return new int[4];
        }
        return o;
    }

    public static String join(int[] o) {
        return o[0] + "." + o[1] + "." + o[2] + "." + o[3];
    }
}
