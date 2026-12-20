package org.prism.projector.core;

/** What SetupActivity does when it starts (plain Java). A dry run (test hook) always shows the wizard and never finishes it. */
public final class SetupGate {
    public enum Action { SHOW, OPEN_HOME, FINISH_AND_HOME }

    private SetupGate() {
    }

    public static Action decide(GeneralStore store, boolean dryRun, int versionCode) {
        boolean done = !dryRun && SetupDone.isDone(store);
        if (done) return Action.OPEN_HOME;
        SetupStartGuard guard = new SetupStartGuard(store);
        guard.started(versionCode);
        if (!dryRun && guard.failing(versionCode)) return Action.FINISH_AND_HOME;
        return Action.SHOW;
    }
}
