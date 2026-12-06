package io.pzcore.patch.plugin;

import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchPlugin;
import io.pzcore.patch.game.zombie.core.textures.TextureIDAssetManagerPatch;
import io.pzcore.patch.game.zombie.core.textures.TexturePatch;
import io.pzcore.patch.game.zombie.fileSystem.FileSystemImplPatch;

/** Asset pipeline and file-system class patches. */
public final class AssetPlugin implements PatchPlugin {
    @Override
    public String id() {
        return "asset";
    }

    @Override
    public void build(PatchApp app) {
        app.add(new TextureIDAssetManagerPatch())
            .add(new TexturePatch())
            .add(new FileSystemImplPatch());
    }
}
