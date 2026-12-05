package io.pzcore;

import io.pzcore.ffi.PzCoreFFI;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Load-screen hooks.
 *
 * ItemPickerJava.Parse builds the loot distribution tables from Lua data. It
 * does not depend on tile definitions or the meta grid, and its output is only
 * used once chunks start populating, so it runs on a background thread while
 * the main load thread parses tile definitions. The join happens before the
 * first Lua event that could touch the same tables.
 */
public final class PzCoreLoadProfiler {
    private static final boolean ASYNC_ITEM_PICKER =
        Boolean.parseBoolean(System.getProperty("pzcore.async.itempicker", "true"));

    private static volatile Thread itemPickerThread;
    private static volatile Throwable itemPickerFailure;
    private static volatile long itemPickerNanos;
    private static Method itemPickerParse;

    private static final Map<String, Long> PHASES = new LinkedHashMap<>();
    private static long phaseStart;
    private static long loadStart;

    private PzCoreLoadProfiler() {}

    public static void beginLoad() {
        PzCoreGameHooks.resetLoadState();
        PzCoreAgent.retransformIsoWorld();
        // The prefetch is a background job and keeps running until the cache
        // is warm. Pausing is opt-in; in practice the paused run left the
        // first load re-reading media cold.
        if (Boolean.parseBoolean(System.getProperty(
            "pzcore.load.pauseDuringLoad", "false"
        ))) {
            pausePrefetch();
        }
        synchronized (PHASES) {
            PHASES.clear();
            // Start at load entry so the phase line covers the whole load,
            // including tile definitions and the meta-grid section that used
            // to be invisible.
            phaseStart = System.nanoTime();
            loadStart = phaseStart;
        }
        PzCoreLog.info("load profile begin");
    }

    public static void sendDone() {
        long totalMs = loadStart == 0L
            ? 0L
            : (System.nanoTime() - loadStart) / 1_000_000L;
        PzCoreLog.info(
            "load profile sendDone vehicleSkips="
                + PzCoreGameHooks.skippedVehicleChecks()
                + " heapMb=" + heapUsedMb()
        );

        PzCoreAgent.startLoadPrefetch();
        resumePrefetch();

        synchronized (PHASES) {
            if (!PHASES.isEmpty()) {
                StringBuilder line = new StringBuilder(
                    "load profile phases total=" + totalMs + "ms"
                );
                for (var entry : PHASES.entrySet()) {
                    line.append(' ').append(entry.getKey())
                        .append('=').append(entry.getValue() / 1_000_000L)
                        .append("ms");
                }
                PzCoreLog.info(line.toString());
                PHASES.clear();
            }
            phaseStart = 0L;
            loadStart = 0L;
        }
    }

    /** Retained for older patches: acts as a boundary at WorldStreamer end. */
    public static void startPhaseTiming() {        synchronized (PHASES) {
            if (phaseStart == 0L) {
                phaseStart = System.nanoTime();
            }
        }
    }

    public static void mark(String phase) {
        synchronized (PHASES) {
            long now = System.nanoTime();
            if (phaseStart != 0L) {
                PHASES.put(phase, now - phaseStart);
            }
            phaseStart = now;
        }

        // Mods and tile definitions are ready here, and the main thread still
        // has the meta-grid wait, map-zones Lua and streaming to do. Start the
        // action-group parse in that window so the player does not pay it.
        if ("tileModDefs".equals(phase)) {
            PzCoreAnimationWarm.warmActionGroupDuringLoad();
        }
    }

    public static void startItemPickerParse() {
        if (!ASYNC_ITEM_PICKER || isMultiplayerClient()) {
            try {
                parseItemPicker();
            } catch (Throwable t) {
                PzCoreLog.warn("item picker parse failed: " + t);
            }
            return;
        }

        itemPickerFailure = null;
        itemPickerNanos = 0L;
        Thread thread = new Thread(() -> {
            long start = System.nanoTime();
            try {
                parseItemPicker();
            } catch (Throwable t) {
                itemPickerFailure = t;
            } finally {
                itemPickerNanos = System.nanoTime() - start;
            }
        }, "pzcore-itempicker");
        thread.setDaemon(true);
        itemPickerThread = thread;
        thread.start();
    }

    public static void awaitItemPickerParse() {
        Thread thread = itemPickerThread;
        if (thread == null) {
            return;
        }

        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        itemPickerThread = null;

        long millis = itemPickerNanos / 1_000_000L;
        if (itemPickerFailure != null) {
            PzCoreLog.warn(
                "item picker async failed after " + millis
                    + "ms, retrying sync: " + itemPickerFailure
            );
            try {
                parseItemPicker();
            } catch (Throwable t) {
                PzCoreLog.warn("item picker sync retry failed: " + t);
            }
            return;
        }

        if (millis >= 20L) {
            PzCoreLog.info("item picker async=" + millis + "ms");
        }
    }

    private static void pausePrefetch() {
        try {
            PzCoreFFI.loadPause();
        } catch (Throwable ignored) {
            // Older native build; prefetch simply keeps running.
        }
    }

    private static void resumePrefetch() {
        try {
            PzCoreFFI.loadResume();
        } catch (Throwable ignored) {
            // Older native build.
        }
    }

    private static void parseItemPicker() throws Exception {
        Method method = itemPickerParse;
        if (method == null) {
            method = Class.forName("zombie.inventory.ItemPickerJava")
                .getMethod("Parse");
            itemPickerParse = method;
        }
        method.invoke(null);
    }

    private static boolean isMultiplayerClient() {
        try {
            return Class.forName("zombie.network.GameClient")
                .getField("client")
                .getBoolean(null);
        } catch (Throwable t) {
            return false;
        }
    }

    private static long heapUsedMb() {
        Runtime runtime = Runtime.getRuntime();
        return (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024);
    }
}
