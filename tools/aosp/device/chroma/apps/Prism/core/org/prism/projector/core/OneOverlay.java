package org.prism.projector.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One Prism panel on screen at a time, for every screen at once (user, 2026-12-18: "prevent once and for all UI
 * superposition"). Prism's overlay screens are translucent windows, so a screen left under another one stayed
 * readable through it: the Bluetooth panel under the remote pairing window, Settings under Bluetooth after pairing.
 *
 * <p>The rule: the screen that has the window focus is the one on top. When a screen takes the focus, every OTHER
 * overlay screen is hidden; a hidden one is shown again when it gets the focus back (its child closed). Opaque
 * screens (Home, Files) are not overlays and are never hidden. Screens of the other Prism processes are told by
 * a broadcast ({@link #elsewhere}); a screen holding the focus ignores it, so a late broadcast cannot hide it.
 *
 * <p>K: the screen (an Activity on the device, a string in the tests). {@link Out#show} only changes how the
 * screen is drawn, never its focus or its life.
 */
public final class OneOverlay<K> {
    public interface Out<K> {
        void show(K screen, boolean on);
    }

    private final Out<K> out;
    private final Map<K, Boolean> overlays = new LinkedHashMap<>();   // this process's overlays -> drawn now
    private K focused;                                                // the screen of ours holding the focus

    public OneOverlay(Out<K> out) {
        this.out = out;
    }

    /** A new overlay screen of this process: drawn (it is about to take the focus). */
    public void add(K screen) {
        overlays.put(screen, true);
    }

    /** The screen is finishing or gone. */
    public void remove(K screen) {
        overlays.remove(screen);
        if (screen.equals(focused)) focused = null;
    }

    /** A screen of this process (overlay or not) took the window focus: it alone is drawn. */
    public void focus(K screen) {
        focused = screen;
        for (Map.Entry<K, Boolean> e : overlays.entrySet()) {
            boolean want = e.getKey().equals(screen);
            if (e.getValue() != want) {
                e.setValue(want);
                out.show(e.getKey(), want);
            }
        }
    }

    /** The screen lost the window focus (a dialog, another window): nothing is hidden for that alone. */
    public void blur(K screen) {
        if (screen.equals(focused)) focused = null;
    }

    /**
     * A screen of another Prism process took the focus: hide all of ours. Ignored while one of ours holds the focus
     * (the broadcast came late: ours is the one on top). Returns false when ignored.
     */
    public boolean elsewhere() {
        if (focused != null) return false;
        for (Map.Entry<K, Boolean> e : overlays.entrySet()) {
            if (e.getValue()) {
                e.setValue(false);
                out.show(e.getKey(), false);
            }
        }
        return true;
    }

    /**
     * A system window over everything (the shutdown countdown) is up: hide all of ours, also the focused one, so no
     * Prism panel stays drawn around it. {@link #uncover} or the next {@link #focus} brings the top one back.
     */
    public void hideAll() {
        for (Map.Entry<K, Boolean> e : overlays.entrySet()) {
            if (e.getValue()) {
                e.setValue(false);
                out.show(e.getKey(), false);
            }
        }
    }

    /** That window is gone: the screen of ours holding the focus (if any) is drawn again; the others stay hidden. */
    public void uncover() {
        if (focused == null) return;
        Boolean b = overlays.get(focused);
        if (b != null && !b) {
            overlays.put(focused, true);
            out.show(focused, true);
        }
    }

    public boolean isShown(K screen) {
        Boolean b = overlays.get(screen);
        return b != null && b;
    }
}
