package io.pzcore.agent;

import io.pzcore.ffi.PzCoreFFI;
import io.pzcore.patch.PzCorePatches;
import io.pzcore.patch.api.PatchApp;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.List;

/**
 * Agent entry point. Composes the patch app and the boot plugins; the actual
 * work lives in {@link PzCoreAgentPlugins} and {@link io.pzcore.patch.plugin}.
 */
public final class PzCoreAgent {
    private static volatile Instrumentation instrumentation;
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
        instrumentation = inst;

        PatchApp.create()
            .insertResource(Instrumentation.class, inst)
            .addPlugins(PzCorePatches.plugins())
            .addPlugins(PzCoreAgentPlugins.all())
            .run();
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

    /** Shutdown hook body: one summary line of cache and load statistics. */
    public static void shutdownSummary() {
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

    /**
     * Class internal name for a manifest id. Class remapping is no longer
     * supported, so the built-in target is the only value.
     */
    private static String manifestClass(String id, String fallback) {
        return fallback;
    }
}
