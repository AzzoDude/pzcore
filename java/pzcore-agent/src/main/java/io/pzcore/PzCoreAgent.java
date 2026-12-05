package io.pzcore;

import io.pzcore.cache.CacheStore;
import io.pzcore.ffi.PzCoreFFI;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.List;

public final class PzCoreAgent {
    private static volatile Instrumentation instrumentation;
    private static volatile boolean loadPrefetchStarted;

    private PzCoreAgent() {}

    public static void premain(String args, Instrumentation inst) {
        PzCoreLog.info("agent starting on " + Thread.currentThread().getName());

        // Release kill switch: if anything is wrong for a user, setting
        // -Dpzcore.enabled=false must leave the game completely untouched.
        if (!Boolean.parseBoolean(System.getProperty("pzcore.enabled", "true"))) {
            PzCoreLog.info("PzCore disabled by pzcore.enabled=false");
            return;
        }

        CacheStore.migrateLegacy();
        try {
            int abi = PzCoreFFI.abiVersion();
            PzCoreLog.info("native ABI = " + abi);
            if (abi != PzCoreFFI.ABI_VERSION) {
                // Never abort game startup for an optional performance mod.
                PzCoreLog.warn(
                    "native ABI mismatch: agent=" + PzCoreFFI.ABI_VERSION
                        + " native=" + abi + "; PzCore disabled"
                );
                return;
            }

            PzCoreLog.info("plugins = " + String.join(", ", PzCoreFFI.plugins()));
        } catch (Throwable t) {
            PzCoreLog.warn("native init failed, PzCore disabled: " + t);
            return;
        }

        instrumentation = inst;

        // Start the prefetch at JVM boot on below-normal threads. The load
        // screen pauses it, so it can use the whole boot window instead of
        // racing a short logo/menu window.
        startLoadPrefetch();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                long[] cache = PzCoreFFI.chunkCacheStats();
                long[] load = PzCoreFFI.loadStats();
                PzCoreLog.info(
                    "summary loadChunks=" + load[0]
                        + " cacheHits=" + cache[0]
                        + " cacheMisses=" + cache[1]
                        + " prefetched=" + cache[2]
                        + " saved=" + cache[5]
                        + " entries=" + cache[4]
                );
            } catch (Throwable ignored) {
                // Diagnostics only.
            }
        }, "pzcore-summary"));

        try {
            inst.addTransformer(new GamePatchTransformer(), true);

            // Some classes are already linked before premain in some launches.
            // Retransform them now so their hooks are guaranteed to be live.
            for (Class<?> type : inst.getAllLoadedClasses()) {
                String name = type.getName();
                if (!"zombie.iso.IsoChunk".equals(name)
                    && !"zombie.modding.ActiveMods".equals(name)
                    && !"zombie.core.textures.TextureIDAssetManager".equals(name)
                    && !"zombie.fileSystem.FileSystemImpl".equals(name)
                    && !"zombie.ZomboidFileSystem".equals(name)
                    && !"zombie.Lua.LuaManager".equals(name)
                    && !"zombie.core.skinnedmodel.model.Model".equals(name)
                    && !"zombie.characters.IsoPlayer".equals(name)
                    && !"zombie.savefile.PlayerDB".equals(name)
                    && !"zombie.iso.IsoCell".equals(name)
                    && !"zombie.characters.IsoGameCharacter".equals(name)
                    && !"zombie.iso.IsoMovingObject".equals(name)
                    && !"zombie.core.skinnedmodel.advancedanimation.AnimationSet".equals(name)
                    && !"zombie.core.skinnedmodel.advancedanimation.AdvancedAnimator".equals(name)) {
                    continue;
                }
                try {
                    inst.retransformClasses(type);
                    PzCoreLog.info("retransformed early-loaded " + name);
                } catch (Throwable t) {
                    PzCoreLog.warn("early retransform failed for " + name + ": " + t);
                }
            }
        } catch (Throwable t) {
            PzCoreLog.warn("agent setup failed, PzCore disabled: " + t);
            return;
        }

        PzCoreStatus.start(PzCoreFFI.ABI_VERSION);
        PzCoreTileJit.install();
        PzCoreLog.info("chunk cache transformer armed");
    }

    /**
     * Starts the native map/media prefetcher once. Called after the load
     * screen finishes, when it no longer competes with the game's own reads.
     */
    public static synchronized void startLoadPrefetch() {
        if (loadPrefetchStarted) {
            return;
        }
        loadPrefetchStarted = true;

        try {
            if (Boolean.getBoolean("pzcore.load.disabled")) {
                PzCoreLog.info("load prefetch disabled");
                return;
            }

            int rc = PzCoreFFI.loadStart(
                System.getProperty("user.dir"),
                System.getProperty("user.home")
            );
            PzCoreLog.info("load prefetch started rc=" + rc);

            Thread.ofPlatform().daemon().name("pzcore-load-report").start(() -> {
                try {
                    Thread.sleep(20_000L);
                } catch (InterruptedException e) {
                    return;
                }

                try {
                    long[] stats = PzCoreFFI.loadStats();
                    PzCoreLog.info(
                        "load prefetch chunks=" + stats[0]
                            + " chunkBytes=" + stats[1]
                            + " files=" + stats[2]
                            + " fileBytes=" + stats[3]
                            + " mapMs=" + stats[4]
                            + " mediaMs=" + stats[5]
                    );
                } catch (Throwable ignored) {
                    // Diagnostics only.
                }
            });
        } catch (Throwable t) {
            PzCoreLog.warn("load prefetch start failed: " + t);
        }
    }

    /**
     * Late retransform used just before IsoMetaGrid.CreateStep1. In some
     * launches the grid class is already loaded before the agent transformer
     * is consulted, so the load-time patch is skipped. Retransforming the
     * loaded class guarantees the cache hooks are present for this world.
     */
    public static void retransformMetaGrid() {
        Instrumentation inst = instrumentation;
        if (inst == null) {
            return;
        }

        List<Class<?>> targets = new ArrayList<>();
        for (Class<?> type : inst.getAllLoadedClasses()) {
            String name = type.getName();
            if ("zombie.iso.IsoMetaGrid".equals(name)
                || "zombie.iso.IsoMetaGrid$MetaGridLoaderThread".equals(name)) {
                targets.add(type);
            }
        }
        if (targets.isEmpty()) {
            return;
        }

        try {
            inst.retransformClasses(targets.toArray(new Class<?>[0]));
            PzCoreLog.info("retransformed meta grid (" + targets.size() + ")");
        } catch (Throwable t) {
            PzCoreLog.warn("meta grid retransform failed: " + t);
            for (StackTraceElement frame : t.getStackTrace()) {
                PzCoreLog.warn("  at " + frame);
            }
        }
    }

    /**
     * Late retransform used before tile definitions are parsed. PZ has shown
     * cases where the early IsoWorld transform is not the copy used by the
     * loading thread; retransforming the loaded class closes that gap.
     */
    public static void retransformIsoWorld() {
        Instrumentation inst = instrumentation;
        if (inst == null) {
            return;
        }

        for (Class<?> type : inst.getAllLoadedClasses()) {
            if (!"zombie.iso.IsoWorld".equals(type.getName())) {
                continue;
            }

            try {
                inst.retransformClasses(type);
            } catch (Throwable t) {
                PzCoreLog.warn("IsoWorld retransform failed: " + t);
                for (StackTraceElement frame : t.getStackTrace()) {
                    PzCoreLog.warn("  at " + frame);
                }
            }
        }
    }
}
