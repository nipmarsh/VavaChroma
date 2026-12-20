package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The input bar's tiles (plain Java): VAVA's order HW7, HW6, HW5, HW2 then USB always last (Task 1 facts), names
 * (CEC device name, else custom label unless empty or "null", else VAVA's name), the dot (TIF state of the input the
 * tile holds is 0; a CEC tile uses the CEC child's state; USB never) and the first focus.
 */
public final class InputBar {
    public static final class Tile {
        public final int number;
        public String name;
        public boolean connected;
        String customLabel;
        String cecId;
        String cecName;
        int portState = -1, cecState = -1;

        Tile(int number) {
            this.number = number;
            this.name = InputIds.vavaName(number);
        }

        void refresh() {
            if (cecId != null) {
                name = cecName;
                connected = cecState == 0;
            } else {
                name = customLabel != null ? customLabel : InputIds.vavaName(number);
                connected = number != InputIds.USB && portState == 0;
            }
        }
    }

    private final List<Tile> tiles = new ArrayList<Tile>();

    public InputBar(boolean showUsb) {
        for (int n : InputIds.BAR) tiles.add(new Tile(n));
        if (showUsb) tiles.add(new Tile(InputIds.USB));
    }

    public List<Tile> tiles() {
        return Collections.unmodifiableList(tiles);
    }

    private Tile port(String tifId) {
        int n = InputIds.number(tifId);
        if (n == InputIds.NONE) return null;
        for (Tile t : tiles) if (t.number == n) return t;
        return null;
    }

    private Tile cec(String tifId) {
        if (tifId == null) return null;
        for (Tile t : tiles) if (tifId.equals(t.cecId)) return t;
        return null;
    }

    /** State of an input (TvInputManager.getInputState). False when the id is not a tile's input; only that dot moves. */
    public boolean setState(String tifId, int state) {
        Tile c = cec(tifId);
        if (c != null) {
            c.cecState = state;
            c.refresh();
            return true;
        }
        Tile t = port(tifId);
        if (t == null) return false;
        t.portState = state;
        t.refresh();
        return true;
    }

    /** TvInputInfo custom label of a port input: used when non-empty and not "null" (trimmed), else VAVA's name. */
    public void setCustomLabel(String tifId, String label) {
        Tile t = port(tifId);
        if (t == null) return;
        String l = label == null ? "" : label.trim();
        t.customLabel = (l.isEmpty() || l.equals("null")) ? null : l;
        t.refresh();
    }

    /** A CEC device on a port: its name replaces the port name and its child state drives the dot. Null child id removes it. */
    public boolean setCecDevice(String portTifId, String cecTifId, String name, int state) {
        Tile t = port(portTifId);
        if (t == null) return false;
        if (cecTifId != null && InputIds.number(cecTifId) != InputIds.NONE) return false; // a port id is no CEC child
        if (cecTifId == null) {
            t.cecId = null;
            t.cecName = null;
            t.cecState = -1;
        } else {
            t.cecId = cecTifId;
            String n = name == null ? "" : name.trim();
            t.cecName = (n.isEmpty() || n.equals("null")) ? InputIds.vavaName(t.number) : n;
            t.cecState = state;
        }
        t.refresh();
        return true;
    }

    /**
     * {@link InputSwitchSession#noSignal} for a bar input: its port state, CEC device or not. False for USB, numbers
     * that are not tiles and ports whose state was never read.
     */
    public boolean noSignal(int number) {
        if (number == InputIds.USB) return false;
        for (Tile t : tiles) {
            if (t.number == number) return InputSwitchSession.noSignal(t.portState, t.cecId != null);
        }
        return false;
    }

    /** VAVA focuses the first tile; the playing input is not selected. */
    public int firstFocus(int lastChannel) {
        return 0;
    }
}
