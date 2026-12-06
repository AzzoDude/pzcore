package io.pzcore.cache;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Asset-pipeline tuning.
 *
 * Vanilla gates texture decoding on a hardcoded 64 MB of live direct buffers
 * (TextureIDAssetManager.waitFileTask) and runs file/image tasks on a 2-4
 * thread pool. With big tile packs the workers spend most of their time asleep
 * in that gate, so the asset barrier is dominated by a throttle rather than by
 * disk or CPU.
 *
 * The budget scales with the heap (half, capped at 2 GB) and the pool uses the
 * available cores, capped at 12 so the render/main threads keep a core pair.
 * Override the pool with -Dpzcore.asset.threads=N when a machine has headroom
 * or needs fewer workers.
 */
public final class PzCoreAssetBudget {
    private static final long MIN_BUDGET = 64L * 1024 * 1024;
    private static final long MAX_BUDGET = 2048L * 1024 * 1024;

    private PzCoreAssetBudget() {}

    /** Replaces the hardcoded 64 MB gate in TextureIDAssetManager. */
    public static long limit() {
        long limit = Runtime.getRuntime().maxMemory() / 2L;
        if (limit < MIN_BUDGET) {
            return MIN_BUDGET;
        }
        if (limit > MAX_BUDGET) {
            return MAX_BUDGET;
        }
        return limit;
    }

    /** Replaces the 2/4-thread pool created by FileSystemImpl. */
    public static ExecutorService assetExecutor() {
        int threads = assetThreads();
        return Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "pzcore-asset");
            thread.setDaemon(true);
            return thread;
        });
    }

    public static int assetThreads() {
        int override = Integer.getInteger("pzcore.asset.threads", 0);
        if (override > 0) {
            return Math.max(1, Math.min(override, 32));
        }

        int cores = Runtime.getRuntime().availableProcessors();
        if (cores <= 4) {
            return Math.max(2, cores);
        }
        return Math.max(4, Math.min(cores - 2, 12));
    }

    private static volatile boolean loading;

    /** The world load window uses the aggressive in-flight cap. */
    public static void beginLoad() {
        loading = true;
    }

    public static void endLoad() {
        loading = false;
    }

    /**
     * Replaces the hardcoded 16 in-flight asset cap in
     * {@code FileSystemImpl.updateAsyncTransactions}.
     *
     * <p>During a world load the barrier is the bottleneck, so allow many
     * tasks (384 by default). Outside it, keep the queue shallow - about five
     * tasks per asset thread - so texture decoding does not pile up memory
     * while the player is just walking around.
     */
    public static int inflightCap() {
        if (loading) {
            return Integer.getInteger("pzcore.asset.inflight", 384);
        }
        return Integer.getInteger(
            "pzcore.asset.inflight.idle", assetThreads() * 5
        );
    }
}
