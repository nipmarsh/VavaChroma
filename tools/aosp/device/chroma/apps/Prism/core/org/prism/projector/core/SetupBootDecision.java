package org.prism.projector.core;

/**
 * What the boot screen ({@code BootHomeActivity}) does about the first setup, before any input jump (plain Java).
 * Setup done: nothing. Not done and a projector set up before Prism's wizard existed ({@link SetupDone#existingOwner}):
 * mark it done and go on as today. Not done and no owner yet (a fresh device, or setup interrupted at a saved step):
 * start the setup wizard instead of the jump.
 */
public final class SetupBootDecision {
    public enum Action { NONE, MARK_DONE, START_SETUP }

    private SetupBootDecision() {
    }

    public static Action decide(GeneralStore store) {
        if (SetupDone.isDone(store)) return Action.NONE;
        if (SetupDone.existingOwner(store)) return Action.MARK_DONE;
        return Action.START_SETUP;
    }
}
