package io.pzcore.cache;


import io.pzcore.agent.PzCoreLog;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Parallel mod-tree walk.
 *
 * ZomboidFileSystem.loadMod walks each installed mod's common/version
 * directories on the loading thread. On a large mod list that is tens of
 * thousands of directory reads. This walks them on a small pool and serves the
 * results to ZomboidFileSystem.searchFolders, preserving the original entry
 * order so mod override precedence is unchanged.
 *
 * The serving path is only active during the first loadMods pass. A later pass
 * (Lua reset, server join) falls back to the engine's walk.
 */
public final class PzCoreModWalk {
    private static final int MIN_VERIFY_ENTRIES = 200;

    private static final ConcurrentHashMap<String, Future<List<String>>> PENDING =
        new ConcurrentHashMap<>();

    private static volatile boolean started;
    private static volatile boolean broken;
    private static volatile boolean verified;
    private static volatile boolean bootDone;
    private static volatile int bootCalls;
    private static volatile int served;
    private static volatile List<String> bootMods;

    private static Field loadListField;

    private PzCoreModWalk() {}

    /** Called from ZomboidFileSystem.loadMod before it walks the mod. */
    public static synchronized void enterMod(Object fileSystem, String modId) {
        if (broken) {
            return;
        }
        if (!started) {
            start(fileSystem);
        }
        if (!started) {
            return;
        }

        List<String> boot = bootMods;
        if (boot == null) {
            return;
        }
        if (bootCalls >= boot.size()) {
            // A second loadMods pass: its file set may differ, so fall back.
            bootDone = true;
            PENDING.clear();
            return;
        }
        bootCalls++;
    }

    /**
     * Called from ZomboidFileSystem.searchFolders. Returns true when the walk
     * was already computed and published to loadList, so the engine can skip.
     */
    public static boolean serve(Object fileSystem, File root) {
        if (!started || broken || bootDone || PENDING.isEmpty()) {
            return false;
        }

        try {
            Future<List<String>> future = PENDING.remove(root.getAbsolutePath());
            if (future == null) {
                return false;
            }

            List<String> result = future.get();

            if (!verified) {
                List<String> serial = new ArrayList<>();
                walk(root, serial);
                if (!serial.equals(result)) {
                    broken = true;
                    PzCoreLog.warn(
                        "mod walk self-test failed (" + result.size()
                            + " vs " + serial.size() + "), using stock walk"
                    );
                    return false;
                }
                if (serial.size() >= MIN_VERIFY_ENTRIES) {
                    verified = true;
                }
            }

            @SuppressWarnings("unchecked")
            List<String> loadList = (List<String>) loadList(fileSystem);
            loadList.addAll(result);
            served++;
            return true;
        } catch (Throwable t) {
            broken = true;
            PzCoreLog.warn("mod walk disabled: " + t);
            return false;
        }
    }

    private static synchronized void start(Object fileSystem) {
        started = true;
        try {
            List<String> mods = asList(invoke(fileSystem, "getModIDs"));
            if (mods == null || mods.isEmpty()) {
                broken = true;
                return;
            }
            bootMods = mods;

            Class<?> infoClass = Class.forName(
                "zombie.gameStates.ChooseGameInfo"
            );
            Method details = infoClass.getMethod(
                "getAvailableModDetails", String.class
            );
            Class<?> modClass = Class.forName(
                "zombie.gameStates.ChooseGameInfo$Mod"
            );
            Method commonDir = modClass.getMethod("getCommonDir");
            Method versionDir = modClass.getMethod("getVersionDir");

            int cores = Runtime.getRuntime().availableProcessors();
            int threads = Math.max(1, Math.min(cores - 2, 8));
            ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
                Thread thread = new Thread(r, "pzcore-modwalk");
                thread.setDaemon(true);
                return thread;
            });

            int roots = 0;
            for (String modId : mods) {
                Object mod = details.invoke(null, modId);
                if (mod == null) {
                    continue;
                }
                roots += submit(pool, (String) commonDir.invoke(mod));
                roots += submit(pool, (String) versionDir.invoke(mod));
            }
            pool.shutdown();
            PzCoreLog.info(
                "mod walk prefetch roots=" + roots + " threads=" + threads
            );
        } catch (Throwable t) {
            broken = true;
            PzCoreLog.warn("mod walk prefetch not started: " + t);
        }
    }

    private static int submit(ExecutorService pool, String dir) {
        if (dir == null || dir.isEmpty()) {
            return 0;
        }
        File root = new File(dir);
        String key = root.getAbsolutePath();
        if (PENDING.containsKey(key)) {
            return 0;
        }
        PENDING.put(key, pool.submit(() -> {
            List<String> out = new ArrayList<>();
            walk(root, out);
            return out;
        }));
        return 1;
    }

    /** Literal transcription of ZomboidFileSystem.searchFolders, minus frame pumping. */
    private static void walk(File file, List<String> out) {
        if (file.isDirectory()) {
            String path = file.getAbsolutePath().replace("\\", "/").replace("./", "");
            if (path.contains("media/maps/")) {
                out.add(path);
            }
            String[] names = file.list();
            if (names == null) {
                return;
            }
            String base = file.getAbsolutePath();
            for (String name : names) {
                walk(new File(base + File.separator + name), out);
            }
        } else {
            out.add(file.getAbsolutePath().replace("\\", "/").replace("./", ""));
        }
    }

    private static Object loadList(Object fileSystem) throws Exception {
        if (loadListField == null) {
            loadListField = fileSystem.getClass().getDeclaredField("loadList");
            loadListField.setAccessible(true);
        }
        return loadListField.get(fileSystem);
    }

    private static Object invoke(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    @SuppressWarnings("unchecked")
    private static List<String> asList(Object value) {
        return value instanceof List<?> list
            ? new ArrayList<>((List<String>) list)
            : null;
    }
}
