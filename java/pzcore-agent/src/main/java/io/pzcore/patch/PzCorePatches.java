package io.pzcore.patch;

import io.pzcore.patch.api.PatchModule;
import io.pzcore.patch.game.zombie.characters.IsoGameCharacterPatch;
import io.pzcore.patch.game.zombie.characters.IsoPlayerPatch;
import io.pzcore.patch.game.zombie.characters.action.ActionGroupPatch;
import io.pzcore.patch.game.zombie.core.skinnedmodel.advancedanimation.AdvancedAnimatorPatch;
import io.pzcore.patch.game.zombie.core.skinnedmodel.ModelManagerPatch;
import io.pzcore.patch.game.zombie.core.skinnedmodel.advancedanimation.AnimationSetPatch;
import io.pzcore.patch.game.zombie.core.skinnedmodel.model.ModelPatch;
import io.pzcore.patch.game.zombie.core.textures.TextureIDAssetManagerPatch;
import io.pzcore.patch.game.zombie.fileSystem.FileSystemImplPatch;
import io.pzcore.patch.game.zombie.gameStates.GameLoadingStateInner1Patch;
import io.pzcore.patch.game.zombie.gameStates.GameLoadingStatePatch;
import io.pzcore.patch.game.zombie.gameStates.LoadingQueueStatePatch;
import io.pzcore.patch.game.zombie.gameStates.MainScreenStatePatch;
import io.pzcore.patch.game.zombie.gameStates.TISLogoStatePatch;
import io.pzcore.patch.game.zombie.iso.IsoCellPatch;
import io.pzcore.patch.game.zombie.iso.IsoChunkPatch;
import io.pzcore.patch.game.zombie.iso.IsoMetaGridMetaGridLoaderThreadPatch;
import io.pzcore.patch.game.zombie.iso.IsoMetaGridPatch;
import io.pzcore.patch.game.zombie.iso.IsoMovingObjectPatch;
import io.pzcore.patch.game.zombie.iso.IsoWorldPatch;
import io.pzcore.patch.game.zombie.Lua.LuaEventManagerPatch;
import io.pzcore.patch.game.zombie.Lua.LuaManagerPatch;
import io.pzcore.patch.game.zombie.ZomboidFileSystemPatch;
import io.pzcore.patch.game.zombie.modding.ActiveModsPatch;
import io.pzcore.patch.game.zombie.network.GameServerPatch;
import io.pzcore.patch.game.zombie.savefile.PlayerDBPatch;
import io.pzcore.patch.game.zombie.scripting.ScriptManagerPatch;
import java.util.List;

/**
 * Explicit patch manifest. No jar scan, no annotation reflection, no runtime
 * override file. Adding a class patch is one line here.
 */
public final class PzCorePatches {
    private PzCorePatches() {}

    public static List<PatchModule> modules() {
        return List.of(
            () -> List.of(
                new ActionGroupPatch(),
                new AnimationSetPatch(),
                new AdvancedAnimatorPatch(),
                new ModelManagerPatch(),
                new IsoMovingObjectPatch(),
                new IsoGameCharacterPatch(),
                new IsoPlayerPatch(),
                new ModelPatch()
            ),
            () -> List.of(new IsoMetaGridPatch(), new IsoMetaGridMetaGridLoaderThreadPatch()),
            () -> List.of(new IsoWorldPatch()),
            () -> List.of(
                new TextureIDAssetManagerPatch(),
                new FileSystemImplPatch()
            ),
            () -> List.of(new IsoChunkPatch()),
            () -> List.of(
                new ActiveModsPatch(),
                new LuaManagerPatch(),
                new ZomboidFileSystemPatch()
            ),
            () -> List.of(
                new GameServerPatch(),
                new GameLoadingStatePatch(),
                new GameLoadingStateInner1Patch(),
                new IsoCellPatch(),
                new TISLogoStatePatch(),
                new MainScreenStatePatch(),
                new LuaEventManagerPatch(),
                new LoadingQueueStatePatch(),
                new PlayerDBPatch(),
                new ScriptManagerPatch()
            )
        );
    }
}
