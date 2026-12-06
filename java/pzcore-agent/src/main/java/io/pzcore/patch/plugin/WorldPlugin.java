package io.pzcore.patch.plugin;

import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchPlugin;
import io.pzcore.patch.game.zombie.iso.IsoCellPatch;
import io.pzcore.patch.game.zombie.iso.IsoChunkPatch;
import io.pzcore.patch.game.zombie.iso.IsoMetaGridMetaGridLoaderThreadPatch;
import io.pzcore.patch.game.zombie.iso.IsoMetaGridPatch;
import io.pzcore.patch.game.zombie.iso.IsoWorldPatch;

/** World, meta-grid, cell and chunk class patches. */
public final class WorldPlugin implements PatchPlugin {
    @Override
    public String id() {
        return "world";
    }

    @Override
    public void build(PatchApp app) {
        app.add(new IsoMetaGridPatch())
            .add(new IsoMetaGridMetaGridLoaderThreadPatch())
            .add(new IsoWorldPatch())
            .add(new IsoCellPatch())
            .add(new IsoChunkPatch());
    }
}
