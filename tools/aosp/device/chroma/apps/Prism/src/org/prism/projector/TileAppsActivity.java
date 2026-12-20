package org.prism.projector;

/**
 * The All apps tile other home screens (Projectivy) list: Prism Home's All apps grid unchanged, declared as its own
 * activity only for its own task affinity (org.prism.projector.tile.apps), so it never opens on top of a Prism Home task
 * and Back returns to the launcher. An activity-alias cannot do that: it takes the target's affinity.
 */
public class TileAppsActivity extends HomeAllAppsActivity {
}
