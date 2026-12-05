package io.pzcore;

import io.pzcore.patch.AssetPatcher;
import io.pzcore.patch.ChunkPatcher;
import io.pzcore.patch.CharacterPatcher;
import io.pzcore.patch.AnimationPatcher;
import io.pzcore.patch.MetaGridPatcher;
import io.pzcore.patch.ModelPatcher;
import io.pzcore.patch.ModdingPatcher;
import io.pzcore.patch.StartupPatcher;
import io.pzcore.patch.WorldPatcher;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** Routes each game class to its focused patcher. */
public final class GamePatchTransformer implements ClassFileTransformer {
    private static final String ISO_CHUNK = "zombie/iso/IsoChunk";
    private static final String GAME_LOADING = "zombie/gameStates/GameLoadingState";
    private static final String ISO_WORLD = "zombie/iso/IsoWorld";
    private static final String ISO_CELL = "zombie/iso/IsoCell";
    private static final String PLAYER_DB = "zombie/savefile/PlayerDB";
    private static final String ZOMBOID_FS = "zombie/ZomboidFileSystem";
    private static final String TIS_LOGO = "zombie/gameStates/TISLogoState";
    private static final String MAIN_SCREEN = "zombie/gameStates/MainScreenState";
    private static final String ISO_META_GRID = "zombie/iso/IsoMetaGrid";
    private static final String META_GRID_THREAD =
        "zombie/iso/IsoMetaGrid$MetaGridLoaderThread";
    private static final String ACTIVE_MODS = "zombie/modding/ActiveMods";
    private static final String TEXTURE_ASSET =
        "zombie/core/textures/TextureIDAssetManager";
    private static final String FILE_SYSTEM_IMPL =
        "zombie/fileSystem/FileSystemImpl";
    private static final String LUA_MANAGER = "zombie/Lua/LuaManager";
    private static final String MODEL = "zombie/core/skinnedmodel/model/Model";
    private static final String ISO_PLAYER = "zombie/characters/IsoPlayer";
    private static final String ISO_GAME_CHARACTER =
        "zombie/characters/IsoGameCharacter";
    private static final String ISO_MOVING_OBJECT = "zombie/iso/IsoMovingObject";
    private static final String ANIMATION_SET =
        "zombie/core/skinnedmodel/advancedanimation/AnimationSet";
    private static final String ADVANCED_ANIMATOR =
        "zombie/core/skinnedmodel/advancedanimation/AdvancedAnimator";

    @Override
    public byte[] transform(
        ClassLoader loader,
        String className,
        Class<?> classBeingRedefined,
        ProtectionDomain protectionDomain,
        byte[] classfileBuffer
    ) {
        if (ISO_CHUNK.equals(className)) {
            return ChunkPatcher.patchIsoChunk(classfileBuffer);
        }
        if (GAME_LOADING.equals(className)) {
            return StartupPatcher.patchGameLoading(classfileBuffer);
        }
        if (ISO_WORLD.equals(className)) {
            return WorldPatcher.patchIsoWorld(
                classfileBuffer, classBeingRedefined != null
            );
        }
        if (ISO_CELL.equals(className)) {
            return StartupPatcher.patchIsoCell(classfileBuffer);
        }
        if (PLAYER_DB.equals(className)) {
            return StartupPatcher.patchPlayerDb(classfileBuffer);
        }
        if (TIS_LOGO.equals(className) || MAIN_SCREEN.equals(className)) {
            return StartupPatcher.patchStartupIdle(classfileBuffer);
        }
        if (ISO_META_GRID.equals(className)) {
            return MetaGridPatcher.patchIsoMetaGrid(classfileBuffer);
        }
        if (META_GRID_THREAD.equals(className)) {
            return MetaGridPatcher.patchMetaGridThread(classfileBuffer);
        }
        if (ACTIVE_MODS.equals(className)) {
            return ModdingPatcher.patchActiveMods(classfileBuffer);
        }
        if (TEXTURE_ASSET.equals(className)) {
            return AssetPatcher.patchTextureAssetManager(classfileBuffer);
        }
        if (FILE_SYSTEM_IMPL.equals(className)) {
            return AssetPatcher.patchFileSystemImpl(classfileBuffer);
        }
        if (LUA_MANAGER.equals(className)) {
            return ModdingPatcher.patchLuaManager(classfileBuffer);
        }
        if (MODEL.equals(className)) {
            return ModelPatcher.patchModel(classfileBuffer);
        }
        if (ISO_PLAYER.equals(className)) {
            return ModelPatcher.patchIsoPlayer(classfileBuffer);
        }
        if (ISO_GAME_CHARACTER.equals(className)) {
            return CharacterPatcher.patchIsoGameCharacter(classfileBuffer);
        }
        if (ISO_MOVING_OBJECT.equals(className)) {
            return CharacterPatcher.patchIsoMovingObject(classfileBuffer);
        }
        if (ANIMATION_SET.equals(className)) {
            return AnimationPatcher.patchAnimationSet(classfileBuffer);
        }
        if (ADVANCED_ANIMATOR.equals(className)) {
            return AnimationPatcher.patchAdvancedAnimator(classfileBuffer);
        }
        if (ZOMBOID_FS.equals(className)) {
            return ModdingPatcher.patchZomboidFileSystem(classfileBuffer);
        }
        return null;
    }
}
