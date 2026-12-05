package io.pzcore;

import java.lang.reflect.Method;

/**
 * Loads the player animation set before the load screen.
 *
 * The first IsoPlayer construction spends ~15 s in
 * AdvancedAnimator.init -> AnimationSet.GetAnimationSet("player"), which parses
 * the AnimSets tree and loads its clips. The set is cached globally, so doing
 * it while the menu is up takes that cost out of Continue.
 */
public final class PzCoreAnimationWarm {
    private static volatile boolean started;
    private static volatile Thread warmThread;

    private PzCoreAnimationWarm() {}

    public static synchronized void warmAsync() {
        if (started) {
            return;
        }
        started = true;

        Thread thread = new Thread(PzCoreAnimationWarm::warm, "pzcore-anim-warm");
        thread.setDaemon(true);
        thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        warmThread = thread;
        thread.start();
    }

    /** Waits for the menu warm-up before a player animation-set load starts. */
    public static void awaitIfPlayer(String animationSetName) {
        if (animationSetName == null
            || !animationSetName.startsWith("player")) {
            return;
        }
        Thread thread = warmThread;
        if (thread == null || thread == Thread.currentThread()) {
            return;
        }
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void warm() {
        long start = System.nanoTime();
        try {
            Class<?> set = Class.forName(
                "zombie.core.skinnedmodel.advancedanimation.AnimationSet"
            );
            Method get = set.getMethod(
                "GetAnimationSet", String.class, boolean.class
            );
            get.invoke(null, "player", false);
            PzCoreLog.info(
                "animation warm player ms="
                    + ((System.nanoTime() - start) / 1_000_000L)
            );
        } catch (Throwable t) {
            PzCoreLog.warn("animation warm failed: " + t);
        }
    }
}
