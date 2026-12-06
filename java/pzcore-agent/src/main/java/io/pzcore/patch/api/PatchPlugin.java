package io.pzcore.patch.api;

import java.util.List;

/**
 * A feature group that contributes class patches, mirroring Bevy's
 * {@code Plugin}.
 *
 * <p>Plugins are built by {@link PatchApp} in dependency order. A plugin
 * declares ordering with {@link #after()} / {@link #before()}; unknown
 * targets are ignored so a plugin stays usable on its own.
 */
public interface PatchPlugin {
    String id();

    default List<Class<? extends PatchPlugin>> after() {
        return List.of();
    }

    default List<Class<? extends PatchPlugin>> before() {
        return List.of();
    }

    /** Registers this plugin's patches on the app. */
    void build(PatchApp app);
}
