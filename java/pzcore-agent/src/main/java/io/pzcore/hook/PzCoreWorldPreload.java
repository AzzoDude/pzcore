package io.pzcore.hook;


import io.pzcore.agent.PzCoreLog;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Stage 3: build the latest save's world while the main menu is up.
 *
 * <p>A cold process spends most of its first load on JIT, class initialisation
 * and world construction, not on disk. A menu reload of the same save is about
 * three times faster because all of that is already warm. This class moves the
 * warm-up to the menu: it runs the stock {@code GameLoadingState} loader at
 * idle menu time, so pressing Continue either adopts the load already in
 * flight or starts one against a fully warm VM.
 *
 * <p>Modes ({@code -Dpzcore.preloadWorld=...}):
 *
 * <ul>
 *   <li>{@code on} (default): preload in the background and adopt it when
 *       Continue is pressed, even if the preload already finished.
 *   <li>{@code probe}: preload in the background; adopt only while it is
 *       still running. Once ready it is left parked and Continue runs the
 *       stock load (which is now warm).
 *   <li>{@code off}: completely inert.
 * </ul>
 *
 * <p>The stock loader is used unmodified. It claims the Lua owner thread in
 * {@code GameLoadingState$1}, and it really does execute Kahlua during world
 * generation ({@code WorldGenChunk}). While a preload runs, the menu's update
 * is blocked so the loader is the only Lua executor; letting both run produced
 * a {@code LuaReturn} {@code ClassCastException}.
 *
 * <p>The preload is skipped for saves that need a Lua reset, a world-version
 * conversion, missing maps or missing mods, or that have no player, so it can
 * never silently mutate a save that the stock Continue would not have loaded.
 */
public final class PzCoreWorldPreload {
    private enum Phase { IDLE, RUNNING, READY, FAILED, DONE }

    private static final String MODE =
        System.getProperty("pzcore.preloadWorld", "on").trim().toLowerCase();
    private static final boolean ENABLED =
        !MODE.isEmpty() && !"off".equals(MODE) && !"false".equals(MODE);
    private static final boolean ADOPT_READY =
        "on".equals(MODE) || "true".equals(MODE) || "adopt".equals(MODE)
            || "auto".equals(MODE);
    private static final boolean AUTO_ADOPT =
        "auto".equals(MODE)
            || Boolean.parseBoolean(
                System.getProperty("pzcore.preloadWorld.auto", "false")
            );
    private static final long DELAY_MS =
        Long.getLong("pzcore.preloadWorld.delay", 500L);
    private static final long RETRY_MS =
        Long.getLong("pzcore.preloadWorld.retry", 500L);
    private static final int MAX_ATTEMPTS = 40;
    private static final long ABANDON_WAIT_MS =
        Long.getLong("pzcore.preloadWorld.abandonWait", 15000L);

    private static volatile Phase phase = Phase.IDLE;
    private static volatile Object instance;
    private static volatile Thread loaderThread;
    private static volatile String saveWorld;
    private static volatile String saveMode;
    private static volatile long nextAttemptMs;
    private static volatile long startNanos;
    private static volatile int attempts;
    private static volatile boolean starting;
    private static volatile boolean autoTriggered;

    private PzCoreWorldPreload() {}

    // --- hooks -----------------------------------------------------------

    /** Called at the top of MainScreenState.update(). */
    public static void tick() {
        if (!ENABLED) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            switch (phase) {
                case IDLE -> {
                    if (now < nextAttemptMs) {
                        return;
                    }
                    attempt(now);
                }
                case RUNNING -> drive(now);
                default -> {
                }
            }
        } catch (Throwable t) {
            fail("tick: " + t);
        }
    }

    /** Called from the stock loader right after it claims the Lua owner thread. */
    public static void afterOwnerSet() {
        // The loader stays the Lua owner for the whole preload. The menu's
        // update is blocked by shouldBlockMenu(), so there is only one Lua
        // executor. Clearing the owner here would let the menu race the
        // loader's worldgen Lua calls (WorldGenChunk).
    }

    /** True while the loader thread is alive (it owns Lua during the preload). */
    public static boolean loaderAlive() {
        Thread thread = loaderThread;
        return ENABLED && thread != null && thread.isAlive();
    }

    /** True while the loader owns Lua and the menu must not run its update. */
    public static boolean shouldBlockMenu() {
        return ENABLED && phase == Phase.RUNNING;
    }

    /**
     * Called by the patched LoadingQueueState.redirectState. Returns an already
     * running GameLoadingState to adopt, or null to keep the stock path.
     */
    public static Object adopt() {
        if (!ENABLED || instance == null) {
            return null;
        }
        Phase p = phase;
        if (p == Phase.FAILED || p == Phase.DONE) {
            return null;
        }
        if (p == Phase.READY && !ADOPT_READY) {
            return null;
        }
        if (!matchesCurrentSave()) {
            String current = currentSaveWorld();
            if (p == Phase.RUNNING) {
                // A different save was chosen while the preload is mid-flight.
                // Drain it first so two loaders never initialise a world at
                // the same time, then fall back to the stock path.
                PzCoreLog.warn(
                    "world preload abandoning running load: current=" + current
                        + " preload=" + saveWorld
                );
                drain();
            } else {
                PzCoreLog.info(
                    "world preload not adopted: save changed current=" + current
                        + " preload=" + saveWorld
                );
                phase = Phase.DONE;
            }
            return null;
        }
        PzCoreLog.info(
            "world preload adopted phase=" + p + " save=" + saveWorld
                + " t=" + elapsedMs()
        );
        return instance;
    }

    /**
     * Called at the top of GameLoadingState.enter(). True when this is the
     * preloaded instance, whose loader is already set up.
     */
    public static boolean skipEnter(Object state) {
        if (!ENABLED || starting || state == null || state != instance) {
            return false;
        }
        Phase p = phase;
        if (p == Phase.FAILED || p == Phase.DONE) {
            return false;
        }
        // The game state machine now owns update() calls.
        phase = Phase.DONE;
        // Restore the input/UI suppression that the skipped enter() would set.
        ClassLoader loader = PzCoreWorldPreload.class.getClassLoader();
        setStaticBoolean(loader, "zombie.ui.UIManager", "suspend", true);
        setStaticBoolean(
            loader, "zombie.input.GameKeyboard", "noEventsWhileLoading", true
        );
        try {
            Class<?> browser = Class.forName(
                "zombie.core.znet.ServerBrowser", false, loader
            );
            browser.getMethod("setSuppressLuaCallbacks", boolean.class)
                .invoke(null, true);
        } catch (Throwable ignored) {
        }
        PzCoreLog.info("world preload entered save=" + saveWorld);
        return true;
    }

    // --- preparation -----------------------------------------------------

    private static void attempt(long now) {
        if (attempts == 0) {
            nextAttemptMs = now + DELAY_MS;
            attempts = 1;
            return;
        }

        Object[] result = runLua(PREP_SCRIPT);
        if (result == null) {
            retry("lua-not-ready", now);
            return;
        }
        if (!asBoolean(result, 0)) {
            String err = result.length > 1 ? String.valueOf(result[1]) : "unknown";
            retry("lua-error:" + err, now);
            return;
        }
        if (!asBoolean(result, 1)) {
            String reason = result.length > 2 ? String.valueOf(result[2]) : "unknown";
            if (isRetryable(reason)) {
                retry(reason, now);
            } else {
                stop(reason);
            }
            return;
        }

        String world = result.length > 3 ? String.valueOf(result[3]) : null;
        String mode = result.length > 4 ? String.valueOf(result[4]) : null;
        start(world, mode);
    }

    private static void start(String world, String mode) {
        if (world == null || world.isEmpty()) {
            stop("no world name");
            return;
        }

        saveWorld = world;
        saveMode = mode;
        ClassLoader loader = PzCoreWorldPreload.class.getClassLoader();

        try {
            Class<?> gls = Class.forName(
                "zombie.gameStates.GameLoadingState", false, loader
            );
            Object state = gls.getDeclaredConstructor().newInstance();
            startNanos = System.nanoTime();
            // Publish the phase before enter() starts the loader thread, so the
            // loader's afterOwnerSet() hook sees RUNNING even on a fast start.
            // The starting flag keeps our own skipEnter() hook from treating
            // this first enter() as an adoption.
            instance = state;
            phase = Phase.RUNNING;
            starting = true;
            try {
                gls.getMethod("enter").invoke(state);
            } finally {
                starting = false;
            }
            loaderThread = (Thread) gls.getField("loader").get(null);
            if (loaderThread == null) {
                fail("enter did not create a loader thread");
                resetMenuState();
                return;
            }
        } catch (InvocationTargetException e) {
            fail("enter: " + e.getCause());
            resetMenuState();
            return;
        } catch (Throwable t) {
            fail("start: " + t);
            resetMenuState();
            return;
        }

        resetMenuState();
        PzCoreLog.info(
            "world preload started save=" + world + " mode=" + mode
                + " luaowner=loader"
        );
        startMonitor();
    }

    /** Samples the stock loader flags so one run explains the cold phases. */
    private static void startMonitor() {
        if (!Boolean.parseBoolean(
            System.getProperty("pzcore.preloadWorld.monitor", "true")
        )) {
            return;
        }
        Thread thread = new Thread(
            PzCoreWorldPreload::monitorLoop, "pzcore-preload-monitor"
        );
        thread.setDaemon(true);
        thread.start();
    }

    private static void monitorLoop() {
        ClassLoader loader = PzCoreWorldPreload.class.getClassLoader();
        Thread watched = loaderThread;
        long start = startNanos;
        try {
            Class<?> gls = Class.forName(
                "zombie.gameStates.GameLoadingState", false, loader
            );
            Field b1 = field(gls, "waitForAssetLoadingToFinish1");
            Field b2 = field(gls, "waitForAssetLoadingToFinish2");
            Object state = instance;

            boolean p1 = false;
            boolean p2 = false;
            boolean pAnim = false;
            boolean pFs = false;
            boolean pDone = false;
            boolean ready = false;

            while (watched != null && watched.isAlive()) {
                long t = (System.nanoTime() - start) / 1_000_000L;
                boolean v1 = b1.getBoolean(state);
                boolean v2 = b2.getBoolean(state);
                boolean anim = modelsLoading(loader);
                boolean fs = fileSystemHasWork(loader);
                boolean done = getStaticBoolean(gls, "done");
                if (v1 != p1) {
                    PzCoreLog.info("preload barrier1=" + v1 + " t=" + t);
                    p1 = v1;
                }
                if (v2 != p2) {
                    PzCoreLog.info("preload barrier2=" + v2 + " t=" + t);
                    p2 = v2;
                }
                if (anim != pAnim) {
                    PzCoreLog.info("preload animLoading=" + anim + " t=" + t);
                    pAnim = anim;
                }
                if (fs != pFs) {
                    PzCoreLog.info("preload fsWork=" + fs + " t=" + t);
                    pFs = fs;
                }
                if (done != pDone) {
                    PzCoreLog.info("preload done=" + done + " t=" + t);
                    pDone = done;
                }
                if (done && !anim && !fs && !ready) {
                    ready = true;
                    PzCoreLog.info("preload assets ready t=" + t);
                }
                Thread.sleep(50L);
            }
            PzCoreLog.info(
                "preload loader exited t="
                    + ((System.nanoTime() - start) / 1_000_000L)
                    + " phase=" + phase
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            PzCoreLog.warn("preload monitor failed: " + t);
        }
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static boolean fileSystemHasWork(ClassLoader loader) {
        try {
            Class<?> window = Class.forName("zombie.GameWindow", false, loader);
            Field field = window.getField("fileSystem");
            Object fs = field.get(null);
            if (fs == null) {
                return false;
            }
            return Boolean.TRUE.equals(
                field.getType().getMethod("hasWork").invoke(fs)
            );
        } catch (Throwable t) {
            return false;
        }
    }

    private static void retry(String reason, long now) {
        attempts++;
        if (attempts > MAX_ATTEMPTS) {
            fail("giving up after " + attempts + " attempts: " + reason);
            return;
        }
        nextAttemptMs = now + RETRY_MS;
        PzCoreLog.info("world preload waiting: " + reason);
    }

    private static boolean isRetryable(String reason) {
        return "lua-not-ready".equals(reason)
            || "no-save-info".equals(reason)
            || "no-sandbox".equals(reason);
    }

    /** A benign reason not to preload; not an error. */
    private static void stop(String reason) {
        phase = Phase.DONE;
        PzCoreLog.info("world preload skipped: " + reason);
        resetMenuState();
    }

    private static void fail(String reason) {
        phase = Phase.FAILED;
        PzCoreLog.warn("world preload failed: " + reason);
        resetMenuState();
    }

    // --- driving ---------------------------------------------------------

    private static void drive(long now) {
        if (instance == null) {
            return;
        }
        ClassLoader loader = PzCoreWorldPreload.class.getClassLoader();
        try {
            Class<?> gls = Class.forName(
                "zombie.gameStates.GameLoadingState", false, loader
            );

            Object currentLoader = gls.getField("loader").get(null);
            if (currentLoader != null && loaderThread != null
                && currentLoader != loaderThread) {
                stop("another loader started");
                return;
            }

            // Do not call update() on a failed loader: its error path tears
            // down the menu UI and Lua state.
            if (getStaticBoolean(gls, "unexpectedError")
                || getStaticBoolean(gls, "worldVersionError")
                || gameFlag("serverDisconnected")
                || gameFlag("playerWrongIP")) {
                fail("loader reported an error");
                return;
            }

            gls.getMethod("update").invoke(instance);

            if (AUTO_ADOPT && !autoTriggered && phase == Phase.RUNNING) {
                Field barrier2 = field(gls, "waitForAssetLoadingToFinish2");
                if (barrier2.getBoolean(instance)) {
                    autoTriggered = true;
                    PzCoreLog.info(
                        "world preload world built; auto-continuing t="
                            + elapsedMs()
                    );
                    forceChangeState(loader);
                }
            }

            if (phase == Phase.RUNNING
                && getStaticBoolean(gls, "done")
                && !worldStreamerBusy(loader)
                && !modelsLoading(loader)) {
                phase = Phase.READY;
                long ms = (System.nanoTime() - startNanos) / 1_000_000L;
                PzCoreLog.info(
                    "world preload ready save=" + saveWorld + " mode=" + saveMode
                        + " ms=" + ms + " adoptReady=" + ADOPT_READY
                );
            }

            if (AUTO_ADOPT && !autoTriggered && phase == Phase.READY) {
                autoTriggered = true;
                PzCoreLog.info(
                    "world preload ready; auto-continuing t=" + elapsedMs()
                );
                forceChangeState(loader);
            }
        } catch (InvocationTargetException e) {
            fail("update: " + e.getCause());
        } catch (Throwable t) {
            fail("drive: " + t);
        }
    }

    /** Switches to the loading screen so the menu stops feeding the file system. */
    private static void forceChangeState(ClassLoader loader) {
        try {
            Class<?> gameState = Class.forName(
                "zombie.gameStates.GameState", false, loader
            );
            Class<?> queue = Class.forName(
                "zombie.gameStates.LoadingQueueState", false, loader
            );
            Object state = queue.getDeclaredConstructor().newInstance();
            Class<?> global = Class.forName(
                "zombie.Lua.LuaManager$GlobalObject", false, loader
            );
            global.getMethod("forceChangeState", gameState)
                .invoke(null, state);
        } catch (Throwable t) {
            PzCoreLog.warn("world preload auto-continue failed: " + t);
        }
    }

    /**
     * Drive a no-longer-wanted preload to completion on the calling (game)
     * thread. Blocking here is deliberate: the loader may be inside world
     * construction, and letting a second loader start beside it would corrupt
     * global world state.
     */
    private static void drain() {
        if (instance == null || phase != Phase.RUNNING) {
            phase = Phase.DONE;
            return;
        }
        ClassLoader loader = PzCoreWorldPreload.class.getClassLoader();
        long deadline = System.currentTimeMillis() + ABANDON_WAIT_MS;
        try {
            Class<?> gls = Class.forName(
                "zombie.gameStates.GameLoadingState", false, loader
            );
            while (System.currentTimeMillis() < deadline) {
                gls.getMethod("update").invoke(instance);
                if (getStaticBoolean(gls, "done")
                    && !worldStreamerBusy(loader)
                    && !modelsLoading(loader)) {
                    break;
                }
                try {
                    Thread.sleep(2L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            PzCoreLog.info("world preload drained save=" + saveWorld);
        } catch (Throwable t) {
            PzCoreLog.warn("world preload drain failed: " + t);
        } finally {
            phase = Phase.DONE;
            resetMenuState();
        }
    }

    // --- save matching ---------------------------------------------------

    private static boolean matchesCurrentSave() {
        String current = currentSaveWorld();
        return current != null && current.equals(saveWorld);
    }

    private static long elapsedMs() {
        return startNanos == 0L
            ? 0L
            : (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static String currentSaveWorld() {
        try {
            Class<?> core = Class.forName(
                "zombie.core.Core", false,
                PzCoreWorldPreload.class.getClassLoader()
            );
            Object value = core.getMethod("gameSaveWorld").invoke(null);
            return value == null ? null : value.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean worldStreamerBusy(ClassLoader loader) {
        try {
            Class<?> ws = Class.forName("zombie.iso.WorldStreamer", false, loader);
            Object streamer = ws.getField("instance").get(null);
            return streamer != null
                && Boolean.TRUE.equals(ws.getMethod("isBusy").invoke(streamer));
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean modelsLoading(ClassLoader loader) {
        try {
            Class<?> mm = Class.forName(
                "zombie.core.skinnedmodel.ModelManager", false, loader
            );
            Object manager = mm.getField("instance").get(null);
            return manager != null
                && Boolean.TRUE.equals(
                    mm.getMethod("isLoadingAnimations").invoke(manager)
                );
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean getStaticBoolean(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field.getBoolean(null);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean gameFlag(String fieldName) {
        try {
            Class<?> window = Class.forName(
                "zombie.GameWindow", false,
                PzCoreWorldPreload.class.getClassLoader()
            );
            Field field = window.getField(fieldName);
            return field.getBoolean(null);
        } catch (Throwable t) {
            return false;
        }
    }

    // --- menu / Lua thread state -----------------------------------------

    private static void resetMenuState() {
        ClassLoader loader = PzCoreWorldPreload.class.getClassLoader();
        setStaticBoolean(loader, "zombie.ui.UIManager", "suspend", false);
        setStaticBoolean(
            loader, "zombie.input.GameKeyboard", "noEventsWhileLoading", false
        );
        try {
            Class<?> browser = Class.forName(
                "zombie.core.znet.ServerBrowser", false, loader
            );
            browser.getMethod("setSuppressLuaCallbacks", boolean.class)
                .invoke(null, false);
        } catch (Throwable ignored) {
        }
        try {
            Class<?> sound = Class.forName("zombie.SoundManager", false, loader);
            Object manager = sound.getField("instance").get(null);
            if (manager != null) {
                sound.getMethod("setMusicState", String.class)
                    .invoke(manager, "MainMenu");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setStaticBoolean(
        ClassLoader loader, String owner, String name, boolean value
    ) {
        try {
            Class<?> type = Class.forName(owner, false, loader);
            Field field = type.getField(name);
            field.setBoolean(null, value);
        } catch (Throwable ignored) {
        }
    }

    private static void clearLuaOwner() {
        try {
            ClassLoader loader = PzCoreWorldPreload.class.getClassLoader();
            Class<?> manager = Class.forName("zombie.Lua.LuaManager", false, loader);
            clearOwner(manager, "thread");
            clearOwner(manager, "debugthread");
        } catch (Throwable ignored) {
        }
    }

    private static void clearOwner(Class<?> manager, String fieldName) {
        try {
            Object thread = manager.getField(fieldName).get(null);
            if (thread == null) {
                return;
            }
            Field owner = thread.getClass().getField("debugOwnerThread");
            owner.set(thread, null);
        } catch (Throwable ignored) {
        }
    }

    // --- Lua -------------------------------------------------------------

    private static Object[] runLua(String script) {
        try {
            ClassLoader loader = PzCoreWorldPreload.class.getClassLoader();
            Class<?> manager = Class.forName("zombie.Lua.LuaManager", false, loader);
            Object thread = manager.getField("thread").get(null);
            Object env = manager.getField("env").get(null);
            if (thread == null || env == null) {
                return null;
            }

            Class<?> table = Class.forName(
                "se.krka.kahlua.vm.KahluaTable", false, loader
            );
            Method rawget = table.getMethod("rawget", Object.class);
            if (rawget.invoke(env, "ipairs") == null) {
                return null;
            }

            Class<?> compiler = Class.forName(
                "se.krka.kahlua.luaj.compiler.LuaCompiler", false, loader
            );
            Class<?> threadClass = Class.forName(
                "se.krka.kahlua.vm.KahluaThread", false, loader
            );

            Method loadstring = compiler.getMethod(
                "loadstring", String.class, String.class, table
            );
            Method call = threadClass.getMethod(
                "pcall", Object.class, Object[].class
            );

            Field rewrite = compiler.getField("rewriteEvents");
            boolean oldRewrite = rewrite.getBoolean(null);
            Object closure;
            try {
                rewrite.setBoolean(null, false);
                closure = loadstring.invoke(null, script, "pzcore-preload", env);
            } finally {
                rewrite.setBoolean(null, oldRewrite);
            }
            return (Object[]) call.invoke(thread, closure, new Object[0]);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean asBoolean(Object[] values, int index) {
        return values != null && values.length > index
            && Boolean.TRUE.equals(values[index]);
    }

    // Mirrors MainScreen.continueLatestSave up to forceChangeState, without the
    // UI, sound or world-version conversion side effects.
    private static final String PREP_SCRIPT = """
        local world = MainScreen and MainScreen.latestSaveWorld
        local mode = MainScreen and MainScreen.latestSaveGameMode
        if not world or world == "" or not mode then
          return false, "no-latest-save"
        end
        if mode == "Multiplayer" then return false, "multiplayer" end
        if ChallengeList then
          for i = 1, #ChallengeList do
            if ChallengeList[i].gameMode == mode then
              return false, "challenge"
            end
          end
        end

        if mode == "Sandbox" then
          getWorld():setGameMode(GameMode.SANDBOX)
        else
          getWorld():setGameMode(mode)
        end
        getWorld():setWorld(world)

        local saveInfo = getSaveInfo(world)
        if not saveInfo or not saveInfo.gameMode then
          return false, "no-save-info"
        end
        if saveInfo.mapName then
          getWorld():setMap(saveInfo.mapName)
        end
        local wv = tonumber(saveInfo.worldVersion)
        local cv = IsoWorld.getWorldVersion()
        if not wv or wv == 0 or wv <= 175 or wv > cv then
          return false, "save-invalid"
        end
        if wv < cv then return false, "save-conversion" end
        if not saveInfo.mapName then return false, "save-invalid" end
        if not MainScreen.checkMapsAvailable(
            saveInfo.mapName, saveInfo.activeMods, {}
        ) then
          return false, "maps-missing"
        end
        if saveInfo.activeMods
            and #MainScreen.getMissingMods(saveInfo.activeMods) > 0 then
          return false, "mods-missing"
        end

        local currentMods = ActiveMods.getById("currentGame")
        if saveInfo.activeMods then
          currentMods:copyFrom(saveInfo.activeMods)
        else
          currentMods:copyFrom(ActiveMods.getById("default"))
        end
        if ActiveMods.requiresResetLua(currentMods) then
          currentMods:copyFrom(ActiveMods.getById("default"))
          return false, "mods-changed"
        end
        if not checkSavePlayerExists() then return false, "no-player" end

        if mode == "Sandbox" then
          MainScreen.instance:setDefaultSandboxVars()
        else
          if not MainScreen.instance or not MainScreen.instance.sandOptions then
            return false, "no-sandbox"
          end
          local preset = MainScreen.instance.sandOptions:getSandboxPreset(mode)
          MainScreen.instance:setSandboxPreset(preset)
        end
        return true, "ok", world, mode
        """;
}
