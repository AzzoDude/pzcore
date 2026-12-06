package io.pzcore.warm;


import io.pzcore.agent.PzCoreLog;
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
    private static volatile boolean actionStarted;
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
     * Loads the player action group during the load, after mods and tile
     * definitions are in place.
     *
     * The first IsoPlayer spends ~3.4 s in ActionGroup.getActionGroup("player"),
     * which parses the actiongroups/player tree. Doing that at the menu was too
     * early and produced a broken action state machine. Tile definitions are
     * early enough to overlap the meta-grid wait and the map-zones Lua event,
     * but late enough that the file system and mods are mounted.
     *
     * ActionGroup.getActionGroup is synchronized, so a player created before
     * this finishes simply waits instead of parsing twice.
     */
    public static synchronized void warmActionGroupDuringLoad() {
        if (actionStarted
            || "off".equals(System.getProperty("pzcore.actionwarm"))) {
            return;
        }
        // Dedicated server has no local player animation state machine to warm.
        if ("true".equalsIgnoreCase(System.getProperty("zomboid.server"))
                || Boolean.getBoolean("pzcore.server")) {
            // fall through only if explicitly forced on
        }
        boolean server = false;
        try { server = io.pzcore.agent.PzCoreModState.isServerMode(); } catch (Throwable ignored) {}
        if (server && !"true".equalsIgnoreCase(System.getProperty("pzcore.actionwarm.server"))) {
            return;
        }
        actionStarted = true;

        Thread thread = new Thread(
            PzCoreAnimationWarm::warmActionGroup, "pzcore-action-warm"
        );
        thread.setDaemon(true);
        // Lowest priority: warmup must never compete with the load thread.
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private static void warmActionGroup() {
        Thread anim = warmThread;
        if (anim != null && anim != Thread.currentThread()) {
            try {
                anim.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }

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
        } finally {
            // The game reloads action groups on some exit paths; allow the
            // next load to warm again if they were reset.
            actionStarted = false;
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
            for (int attempt = 1; attempt <= 2; attempt++) {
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
                            + (attempt > 1 ? " (retry)" : "")
                    );
                    return;
                } catch (Throwable t) {
                    Throwable c = t;
                    while (c.getCause() != null && c.getCause() != c) c = c.getCause();
                    if (attempt < 2) {
                        PzCoreLog.warn("animation warm attempt " + attempt + " failed: " + c + " (retrying)");
                        try { Thread.sleep(2000L); } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    } else {
                        PzCoreLog.warn("animation warm failed: " + t + " cause=" + c);
                    }
                }
            }
        } finally {
            // IngameState.exit calls AnimationSet.Reset(), so a return to the
            // menu must warm again or the next load re-parses the set.
            started = false;
        }
    }
}
