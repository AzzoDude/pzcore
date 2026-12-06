package io.pzcore.warm;


import io.pzcore.agent.PzCoreLog;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
        "zombie.gameStates.GameLoadingState$1",
        // entity engine: GameEntityManager.Init builds all of this on the
        // first save load (multi-second on the client otherwise)
        "zombie.entity.GameEntityManager",
        "zombie.entity.Engine",
        "zombie.entity.EngineSystem",
        "zombie.entity.CustomBuckets",
        "zombie.entity.components.crafting.CraftLogicSystem",
        "zombie.entity.components.crafting.MashingLogicSystem",
        "zombie.entity.components.crafting.FurnaceLogicSystem",
        "zombie.entity.components.resources.LogisticsSystem",
        "zombie.entity.components.resources.ResourceUpdateSystem",
        "zombie.entity.components.fluids.FluidContainerUpdateSystem",
        "zombie.entity.MetaEntitySystem",
        "zombie.entity.InventoryItemSystem",
        "zombie.entity.UsingPlayerUpdateSystem",
        "zombie.entity.system.RenderLastSystem",
        "zombie.entity.EntityDebugger"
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
        AtomicInteger loaded = new AtomicInteger();
        AtomicInteger missing = new AtomicInteger();
        ClassLoader loader = PzCoreClassWarm.class.getClassLoader();

        int n = Math.max(2, Math.min(Runtime.getRuntime().availableProcessors(), 8));
        ExecutorService ex = Executors.newFixedThreadPool(n, r -> {
            Thread t = new Thread(r, "pzcore-class-warm");
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return t;
        });
        for (String name : CLASSES) {
            ex.submit(() -> {
                try {
                    Class.forName(name, false, loader);
                    loaded.incrementAndGet();
                } catch (Throwable t) {
                    missing.incrementAndGet();
                }
            });
        }
        ex.shutdown();
        try {
            ex.awaitTermination(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        PzCoreLog.info(
            "class warm loaded=" + loaded.get()
                + " missing=" + missing.get()
                + " threads=" + n
                + " ms=" + ((System.nanoTime() - start) / 1_000_000L)
        );
    }
}
