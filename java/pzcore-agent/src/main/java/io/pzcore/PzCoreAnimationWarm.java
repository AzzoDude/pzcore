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
    private static volatile boolean menuStarted;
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

    /**
     * Main-menu warm: animation set first, then the player action group.
     *
     * ActionGroup.getActionGroup("player") lazily parses actiongroups/player
     * and costs ~3.4 s on the first IsoPlayer. The main menu is after mods and
     * the virtual file system are mounted, so the parsed group is complete and
     * is reused by the load. The method is patched synchronized, so a very
     * fast Continue waits for this warm instead of parsing twice.
     */
    public static synchronized void warmMenuAsync() {
        warmAsync();
        if (menuStarted
            || "off".equals(System.getProperty("pzcore.actionwarm"))) {
            return;
        }
        menuStarted = true;

        Thread thread = new Thread(
            PzCoreAnimationWarm::warmActionGroup, "pzcore-action-warm"
        );
        thread.setDaemon(true);
        thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        thread.start();
    }

    private static void warmActionGroup() {
        awaitAnimationWarm();
        long start = System.nanoTime();
        try {
            Class<?> group = Class.forName(
                "zombie.characters.action.ActionGroup"
            );
            Method get = group.getMethod("getActionGroup", String.class);
            get.invoke(null, "player");
            PzCoreLog.info(
                "action warm player ms="
                    + ((System.nanoTime() - start) / 1_000_000L)
            );
        } catch (Throwable t) {
            PzCoreLog.warn("action warm failed: " + t);
        }
    }

    private static void awaitAnimationWarm() {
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
