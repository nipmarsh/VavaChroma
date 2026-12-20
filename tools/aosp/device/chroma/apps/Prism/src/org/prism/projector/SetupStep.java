package org.prism.projector;

import android.view.KeyEvent;
import android.view.View;

/** One page of Prism's first setup. */
interface SetupStep {
    /** The page (built once). */
    View view();

    /** The page is on screen: start listening, take focus. */
    void shown();

    /** The page left the screen: stop listening. */
    void hidden();

    /** A key before the activity's own handling (Back included); true = used. */
    boolean key(KeyEvent e);
}
