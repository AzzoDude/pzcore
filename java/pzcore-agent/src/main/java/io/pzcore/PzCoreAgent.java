package io.pzcore;

import io.pzcore.ffi.PzCoreFFI;
import java.lang.instrument.Instrumentation;

public final class PzCoreAgent {
    private static volatile Instrumentation instrumentation;
    private static volatile boolean loadPrefetchStarted;

    private PzCoreAgent() {}

    public static void premain(String args, Instrumentation inst) {
        instrumentation = inst;
        PzCoreLog.info("agent starting on " + Thread.currentThread().getName());

        int abi = PzCoreFFI.abiVersion();
        PzCoreLog.info("native ABI = " + abi);
        if (abi != PzCoreFFI.ABI_VERSION) {
            throw new IllegalStateException("PzCore ABI mismatch: " + abi);
        }

        PzCoreLog.info("plugins = " + String.join(", ", PzCoreFFI.plugins()));

        // The prefetch reads the same mods/Lua/tile files the load screen is
        // about to read. It is only useful for chunk streaming after the load,
        // so it starts at SendDone unless explicitly forced early.
        if (Boolean.getBoolean("pzcore.load.prefetch.early")) {
            startLoadPrefetch();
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
        }, "pzcore-summary"));

        inst.addTransformer(new GamePatchTransformer(), true);

        // IsoChunk is normally not loaded this early, but retransform it if it is.
        for (Class<?> type : inst.getAllLoadedClasses()) {
            if ("zombie.iso.IsoChunk".equals(type.getName())) {
                try {
                    inst.retransformClasses(type);
                    PzCoreLog.info("retransformed early-loaded IsoChunk");
                } catch (Throwable t) {
                    PzCoreLog.warn("early IsoChunk retransform failed: " + t);
                }
                break;
            }
        }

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
