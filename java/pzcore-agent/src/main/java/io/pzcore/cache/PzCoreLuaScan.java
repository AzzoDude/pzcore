package io.pzcore.cache;


import io.pzcore.agent.PzCoreLog;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * Lua directory walk with one path resolution per directory.
 *
 * LuaManager.searchFolders calls getCanonicalFile() inside its child loop, so
 * a directory with N entries pays N identical canonical-path resolutions. This
 * resolves the directory once and publishes the same relative .lua paths to
 * LuaManager.loadList.
 */
public final class PzCoreLuaScan {
    private static volatile boolean broken;
    private static volatile boolean announced;
    private static volatile int files;

    private static Method relativeFile;
    private static Field loadListField;
    private static Object fileSystem;

    private PzCoreLuaScan() {}

    /**
     * Called from LuaManager.searchFolders. Returns true when the whole tree
     * was walked here, so the engine body can be skipped.
     */
    public static boolean scan(URI base, File root) {
        if (broken) {
            return false;
        }
        try {
            walk(base, root);
            if (!announced) {
                announced = true;
                PzCoreLog.info("lua scan: one path resolution per directory");
            }
            return true;
        } catch (Throwable t) {
            broken = true;
            PzCoreLog.warn("lua scan disabled: " + t);
            return false;
        }
    }

    private static void walk(URI base, File file) throws Exception {
        if (file.isDirectory()) {
            String[] names = file.list();
            if (names == null) {
                return;
            }
            String canonical = file.getCanonicalFile().getAbsolutePath();
            for (String name : names) {
                walk(base, new File(canonical + File.separator + name));
            }
            return;
        }

        if (!file.getAbsolutePath().toLowerCase(Locale.ENGLISH).endsWith(".lua")) {
            return;
        }

        if (loadListField == null) {
            try {
                Class<?> manager = Class.forName("zombie.Lua.LuaManager");
                loadListField = manager.getField("loadList");
            } catch (Throwable t) {
                broken = true;
                throw new IOException(t);
            }
        }
        if (fileSystem == null || relativeFile == null) {
            try {
                fileSystem = Class.forName("zombie.ZomboidFileSystem")
                    .getField("instance")
                    .get(null);
                relativeFile = fileSystem.getClass().getMethod(
                    "getRelativeFile", URI.class, String.class
                );
            } catch (Throwable t) {
                broken = true;
                throw new IOException(t);
            }
        }

        String relative = (String) relativeFile.invoke(
            fileSystem, base, file.getAbsolutePath()
        );
        @SuppressWarnings("unchecked")
        List<String> list = (List<String>) loadListField.get(null);
        list.add(relative.toLowerCase(Locale.ENGLISH));
        files++;
    }
}
