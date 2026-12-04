package io.pzcore;

/**
 * Load-screen hooks. The chunk profiler proved that chunk population runs
 * after SendDone, so it was removed to keep the chunk path free of timing
 * overhead and the log free of post-load noise.
 */
public final class PzCoreLoadProfiler {
    private PzCoreLoadProfiler() {}

    public static void beginLoad() {
        PzCoreGameHooks.resetLoadState();
        PzCoreAgent.retransformIsoWorld();
        PzCoreLog.info("load profile begin");
    }

    public static void sendDone() {
        PzCoreLog.info(
            "load profile sendDone vehicleSkips="
                + PzCoreGameHooks.skippedVehicleChecks()
        );
    }
}
