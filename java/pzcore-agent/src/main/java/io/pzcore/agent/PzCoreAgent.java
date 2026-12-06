package io.pzcore.agent;



import io.pzcore.agent.GamePatchTransformer;
import io.pzcore.cache.PzCoreTileJit;
import io.pzcore.cache.CacheStore;
import io.pzcore.ffi.PzCoreFFI;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.List;

public final class PzCoreAgent {
    private static volatile Instrumentation instrumentation;
    private static volatile GamePatchTransformer transformer;
    private static volatile boolean loadPrefetchStarted;

    private PzCoreAgent() {}

    public static void premain(String args, Instrumentation inst) {
        // Release kill switch: if anything is wrong for a user, setting
        // -Dpzcore.enabled=false must leave the game completely untouched.
        if (!Boolean.parseBoolean(System.getProperty("pzcore.enabled", "true"))) {
            PzCoreLog.info("PzCore disabled by pzcore.enabled=false");
            return;
        }

        // The in-game mod toggle writes Zomboid/mods/default.txt (and the
        // latest save's mods.txt). If PzCore is not in the active list, stay
        // completely inert: no transformer, no prefetch, no native library.
        if (!PzCoreModState.isEnabled()) {
            PzCoreLog.info("PzCore disabled: mod is off in the active mod list");
            return;
        }

        PzCoreLog.info("agent starting on " + Thread.currentThread().getName());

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

        // Dedicated server has no main menu/logo states, so trigger warmups here.
        if (PzCoreModState.isServerMode()) {
            // Start warmups in parallel (each is async / cheap to kick off).
            try { io.pzcore.meta.PzCoreMetaCache.preloadAsync(); } catch (Throwable ignored) {}
            try { io.pzcore.cache.PzCoreTileCache.prereadAsync(); } catch (Throwable ignored) {}
            // The player animation set is only parsed when a player joins; on a
            // server, parsing it at boot just steals I/O from the asset phase.
            // Opt-in only on server: -Dpzcore.anim.server=true
            if (Boolean.getBoolean("pzcore.anim.server")) {
                try { io.pzcore.warm.PzCoreAnimationWarm.warmAsync(); } catch (Throwable ignored) {}
            }
            try { io.pzcore.warm.PzCoreClassWarm.warmAsync(); } catch (Throwable ignored) {}
            PzCoreLog.info("server warmups started");
        } else {
            // Client: start meta cache preload early (before logo/menu) so the
            // first save load can reuse the prebuilt grid.
            try { io.pzcore.meta.PzCoreMetaCache.preloadAsync(); } catch (Throwable ignored) {}
        }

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
            try { io.pzcore.cache.PzCoreLuaBytecode.logStats(); } catch (Throwable ignored) {}
        }, "pzcore-summary"));

        try {
            GamePatchTransformer patchTransformer = new GamePatchTransformer();
            transformer = patchTransformer;
            inst.addTransformer(patchTransformer, true);

            // Some classes are already linked before premain in some launches.
            // Retransform the manifest's early entries so their hooks are live.
            for (Class<?> type : inst.getAllLoadedClasses()) {
                String name = type.getName();
                if (!patchTransformer.isEarlyClass(name.replace('.', '/'))) {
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

        String gridClass = manifestClass(
            "metaGrid", "zombie/iso/IsoMetaGrid"
        );
        String threadClass = manifestClass(
            "metaGridThread", "zombie/iso/IsoMetaGrid$MetaGridLoaderThread"
        );

        List<Class<?>> targets = new ArrayList<>();
        for (Class<?> type : inst.getAllLoadedClasses()) {
            String name = type.getName().replace('.', '/');
            if (gridClass.equals(name) || threadClass.equals(name)) {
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
     * Class internal name for a manifest id. Class remapping is no longer
     * supported, so the built-in target is the only value.
     */
    private static String manifestClass(String id, String fallback) {
        return fallback;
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

        String worldClass = manifestClass("world", "zombie/iso/IsoWorld");
        for (Class<?> type : inst.getAllLoadedClasses()) {
            if (!worldClass.equals(type.getName().replace('.', '/'))) {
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
