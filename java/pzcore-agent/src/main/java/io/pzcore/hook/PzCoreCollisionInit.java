package io.pzcore.hook;


import io.pzcore.agent.PzCoreLog;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Starts MapCollisionData.init on a background thread so it overlaps the
 * single-threaded Lua/zone part of IsoWorld.init.
 *
 * The init only fills collision tables from meta-grid cell headers
 * (read-only) and never touches sprite, zone or Lua state, so it can run next
 * to doMapZones. The main thread joins at the stock call site, which is still
 * before WorldStreamer streams any chunk, so ordering is unchanged.
 *
 * Disable with -Dpzcore.async.collision=false to fall back to inline init.
 */
public final class PzCoreCollisionInit {
    private static final boolean ASYNC =
        Boolean.parseBoolean(System.getProperty("pzcore.async.collision", "true"));

    private static volatile Thread thread;
    private static volatile long elapsedNanos;
    private static volatile Throwable failure;

    private PzCoreCollisionInit() {}

    /** Called right after IsoMetaGrid.CreateStep2 created the cell headers. */
    public static synchronized void start(Object world) {
        if (!ASYNC || thread != null) {
            return;
        }

        try {
            Field gridField = world.getClass().getField("metaGrid");
            Object grid = gridField.get(world);
            if (grid == null) {
                return;
            }

            Class<?> mcdClass = Class.forName("zombie.MapCollisionData");
            Object mcd = mcdClass.getField("instance").get(null);
            Method init = mcdClass.getMethod(
                "init", Class.forName("zombie.iso.IsoMetaGrid")
            );

            failure = null;
            elapsedNanos = 0L;

            Thread worker = new Thread(() -> {
                long begin = System.nanoTime();
                try {
                    init.invoke(mcd, grid);
                } catch (Throwable t) {
                    failure = t;
                } finally {
                    elapsedNanos = System.nanoTime() - begin;
                }
            }, "pzcore-collision-init");
            worker.setDaemon(true);
            thread = worker;
            worker.start();
        } catch (Throwable t) {
            failure = t;
            thread = null;
        }
    }

    /**
     * Replaces the stock MapCollisionData.init call. The instance and grid are
     * passed through unchanged, so this can run inline when async is off.
     */
    public static synchronized void awaitInit(Object mcd, Object grid) {
        Thread worker = thread;
        if (worker == null) {
            initInline(mcd, grid);
            return;
        }

        long waitBegin = System.nanoTime();
        try {
            worker.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        thread = null;

        long waitedMillis = (System.nanoTime() - waitBegin) / 1_000_000L;
        if (failure != null) {
            Throwable t = failure;
            failure = null;
            PzCoreLog.warn("collision init async failed: " + t);
            initInline(mcd, grid);
            return;
        }

        long millis = elapsedNanos / 1_000_000L;
        if (millis >= 20L) {
            PzCoreLog.info(
                "collision init async=" + millis + "ms waited=" + waitedMillis + "ms"
            );
        }
    }

    private static void initInline(Object mcd, Object grid) {
        try {
            Method init = mcd.getClass().getMethod(
                "init", Class.forName("zombie.iso.IsoMetaGrid")
            );
            init.invoke(mcd, grid);
        } catch (Throwable t) {
            PzCoreLog.warn("collision init failed: " + t);
        }
    }
}
