package org.prism.projector;

/**
 * The Help tile other home screens (Projectivy) list: Prism's Help screen unchanged, declared as its own activity only
 * for its own task affinity (org.prism.projector.tile.help), so it never opens on top of a Prism settings task and Back
 * returns to the launcher. An activity-alias cannot do that: it takes the target's affinity.
 */
public class TileHelpActivity extends AboutHelpActivity {
    /**
     * Back from Help's root closes it. Not super.onBackPressed(): this is a launcher activity at the root of its own task,
     * so Android 12+ would move the task to the back (a system task animation that ignores the Overlay theme's
     * windowAnimationStyle @null and flashes) rather than finish it, as MainActivity.onBackPressed explains.
     */
    @Override
    public void onBackPressed() {
        if (closeAnswer()) return;              // an open answer closes first, as in Help from About
        if (isTaskRoot()) {
            finishAndRemoveTask();
        } else {
            finish();
        }
        overridePendingTransition(0, 0);
    }
}
