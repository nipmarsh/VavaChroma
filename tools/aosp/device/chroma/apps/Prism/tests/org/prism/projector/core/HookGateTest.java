package org.prism.projector.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HookGateTest {
    @Test public void hooksAndStatusAreTestEntries() {
        assertTrue(HookGate.isTestEntry("org.prism.projector.LightHook"));
        assertTrue(HookGate.isTestEntry("org.prism.projector.AudioSyncHook"));
        assertTrue(HookGate.isTestEntry("org.prism.projector.PowerMenuHook"));
        assertTrue(HookGate.isTestEntry("org.prism.projector.StatusActivity"));
    }

    @Test public void realScreensAreNot() {
        assertFalse(HookGate.isTestEntry("org.prism.projector.LightActivity"));
        assertFalse(HookGate.isTestEntry("org.prism.projector.RemotePairActivity"));
        assertFalse(HookGate.isTestEntry("org.prism.projector.Hook"));
        assertFalse(HookGate.isTestEntry("com.other.LightHook"));
        assertFalse(HookGate.isTestEntry("org.prism.projector.inner.LightHook"));
        assertFalse(HookGate.isTestEntry(null));
    }

    @Test public void refusedOnlyOnReleaseBuilds() {
        assertTrue(HookGate.refuse("org.prism.projector.LightHook", false));
        assertTrue(HookGate.refuse("org.prism.projector.StatusActivity", false));
        assertFalse(HookGate.refuse("org.prism.projector.LightHook", true));
        assertFalse(HookGate.refuse("org.prism.projector.StatusActivity", true));
        assertFalse(HookGate.refuse("org.prism.projector.LightActivity", false));
    }
}
