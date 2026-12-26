package org.prism.projector.core;

/**
 * Tries a headphone connection again when it broke off while connecting, no Android. B&amp;O Portal, 2026-12-25: right
 * after pairing, and when the headphones call first, they leave our first sound question unanswered (4 s), the stack
 * gives up and they hang up ~2.3 s later; the next connection, on a fresh link, works. So one lost try is not told to
 * the person: it is made again, {@link #MAX} times at most within {@link #WINDOW_MS}.
 */
public final class BluetoothRetry {
    // BluetoothProfile states
    public static final int DISCONNECTED = 0, CONNECTING = 1, CONNECTED = 2;
    /** After the headphones' own hang-up, so that the new try gets a fresh link. */
    public static final long DELAY_MS = 4000;
    public static final long WINDOW_MS = 60000;
    public static final int MAX = 2;

    private String device;
    private int tries;
    private long first;

    /** A sound connection changed at {@code now} (ms, any steady clock): true = connect again after {@link #DELAY_MS}. */
    public boolean onState(String address, int before, int state, long now) {
        if (address == null) return false;
        if (state == CONNECTED) {
            if (address.equals(device)) device = null;
            return false;
        }
        if (before != CONNECTING || state != DISCONNECTED) return false;
        if (!address.equals(device) || now - first >= WINDOW_MS) {
            device = address;
            tries = 0;
            first = now;
        }
        return ++tries <= MAX;
    }

    /** When the delay is over: still paired, Bluetooth on, and not connected by someone else meanwhile. */
    public static boolean stillWanted(boolean adapterOn, boolean bonded, int state) {
        return adapterOn && bonded && state == DISCONNECTED;
    }
}
