package io.pzcore.warm;


import io.pzcore.agent.PzCoreLog;
/**
 * Loads the classes used by the load path while the menu is up.
 *
 * This is class loading/linking only (initialize=false): no game state is
 * touched and no static initializer runs. It removes the class-loading part of
 * a cold first load; the JIT/parsed-object part still needs the actual load,
 * which is why a menu reload remains faster.
 */
public final class PzCoreClassWarm {
    private static volatile boolean started;

    private static final String[] CLASSES = {
        // world / meta / streaming
        "zombie.iso.IsoWorld",
        "zombie.iso.IsoMetaGrid",
        "zombie.iso.IsoMetaGrid$MetaGridLoaderThread",
        "zombie.iso.IsoMetaCell",
        "zombie.iso.LotHeader",
        "zombie.iso.BuildingDef",
        "zombie.iso.RoomDef",
        "zombie.iso.zones.Zone",
        "zombie.iso.zones.Zone$PolygonHit",
        "zombie.iso.zones.ZoneGeometryType",
        "zombie.iso.zones.ZoneHandler",
        "zombie.iso.IsoCell",
        "zombie.iso.IsoChunk",
        "zombie.iso.IsoChunkMap",
        "zombie.iso.WorldStreamer",
        "zombie.iso.LightingThread",
        "zombie.iso.sprite.IsoSpriteManager",
        "zombie.iso.sprite.IsoSprite",
        "zombie.iso.sprite.IsoSpriteInstance",
        "zombie.iso.objects.IsoTree",
        "zombie.iso.objects.IsoRock",
        "zombie.iso.objects.IsoDeadBody",
        "zombie.iso.IsoMovingObject",
        "zombie.iso.IsoObject",
        // characters
        "zombie.characters.IsoPlayer",
        "zombie.characters.IsoGameCharacter",
        "zombie.characters.IsoLivingCharacter",
        "zombie.characters.IsoZombie",
        "zombie.characters.SurvivorDesc",
        "zombie.characters.BodyDamage.BodyPart",
        "zombie.characters.action.ActionGroup",
        "zombie.characters.action.ActionState",
        // lua / scripting
        "zombie.Lua.LuaManager",
        "zombie.Lua.LuaEventManager",
        "zombie.Lua.Event",
        "zombie.scripting.ScriptManager",
        "se.krka.kahlua.vm.LuaClosure",
        "se.krka.kahlua.vm.LuaThread",
        "se.krka.kahlua.vm.LuaCallFrame",
        "se.krka.kahlua.vm.KahluaTableImpl",
        // inventory / map data
        "zombie.inventory.ItemPickerJava",
        "zombie.inventory.ItemConfigurator",
        "zombie.MapCollisionData",
        "zombie.iso.weather.ClimateManager",
        // model / asset pipeline
        "zombie.core.skinnedmodel.ModelManager",
        "zombie.core.skinnedmodel.model.Model",
        "zombie.core.skinnedmodel.animation.AnimationClip",
        "zombie.core.skinnedmodel.advancedanimation.AnimationSet",
        "zombie.core.textures.TextureIDAssetManager",
        "zombie.fileSystem.FileSystemImpl",
        "zombie.ZomboidFileSystem",
        // loading state
        "zombie.gameStates.GameLoadingState",
        "zombie.gameStates.GameLoadingState$1"
    };

    private PzCoreClassWarm() {}

    public static synchronized void warmAsync() {
        if (started || "off".equals(System.getProperty("pzcore.classwarm"))) {
            return;
        }
        started = true;

        Thread thread = new Thread(
            PzCoreClassWarm::warm, "pzcore-class-warm"
        );
        thread.setDaemon(true);
        thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        thread.start();
    }

    private static void warm() {
        long start = System.nanoTime();
        int loaded = 0;
        int missing = 0;
        ClassLoader loader = PzCoreClassWarm.class.getClassLoader();

        for (String name : CLASSES) {
            try {
                Class.forName(name, false, loader);
                loaded++;
            } catch (Throwable t) {
                missing++;
            }
        }

        PzCoreLog.info(
            "class warm loaded=" + loaded
                + " missing=" + missing
                + " ms=" + ((System.nanoTime() - start) / 1_000_000L)
        );
    }
}
