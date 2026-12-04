package io.pzcore;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Binary cache for the base-game tile definition property pass.
 *
 * The first pass over media/tile_definitions only collects PropertyValueMap
 * values and tile image names. Mods are always parsed normally, so invalidating
 * this cache only requires the base .tiles files to be unchanged.
 */
public final class PzCoreTileCache {
    private static final boolean ENABLED =
        Boolean.parseBoolean(System.getProperty("pzcore.cache.tiles", "true"));
    private static final int MAGIC = 0x505A5443; // PZTC
    private static final int VERSION = 1;

    private static final Path GAME_DIR = Path.of(
        System.getProperty("user.dir", ".")
    ).toAbsolutePath().normalize();
    private static final Path TILE_DIR = GAME_DIR.resolve("media/tile_definitions");
    private static final Path CACHE_FILE = Path.of(
        System.getProperty("user.home"), "Zomboid", "PzCore", "tile-props.bin"
    );
    private static final Set<String> BASE_FILE_NAMES = Set.of(
        "newtiledefinitions.tiles",
        "tiledefinitions_erosion.tiles",
        "tiledefinitions_overlays.tiles",
        "tiledefinitions_b42chunkcaching.tiles",
        "tiledefinitions_noiseworks.patch.tiles",
        "jumbo_trees_big.tiles",
        "jumbo_trees.tiles"
    );

    private static Field worldInstanceField;
    private static Field propertyMapField;
    private static Method tileImagesMethod;
    private static Object cachedWorld;

    private static boolean attempted;
    private static boolean loaded;
    private static boolean saved;
    private static boolean tainted;

    private PzCoreTileCache() {}

    /**
     * Called from the LoadTileDefinitionsPropertyStrings wrapper for every
     * file. Only the seven base-game files are eligible; mod files always take
     * the stock path.
     *
     * @return true when the cache was applied and this file can be skipped.
     */
    public static synchronized boolean shouldSkipPropertyFile(String filename) {
        if (!ENABLED || filename == null) {
            return false;
        }

        // A new IsoWorld means a new load. Re-arm before the attempted check,
        // otherwise the second load in one process keeps the first miss state.
        refreshWorld();

        if (!isBasePropertyFile(filename)) {
            // A mod can override one of the seven names. Never skip or cache
            // in that case, otherwise the vanilla cache would mask the mod.
            if (BASE_FILE_NAMES.contains(fileName(filename))) {
                tainted = true;
            }
            return false;
        }

        if (tainted) {
            return false;
        }

        if (!attempted) {
            beginLoad();
        }
        return loaded;
    }

    private static boolean isBasePropertyFile(String filename) {
        try {
            Path path = Path.of(filename).toAbsolutePath().normalize();
            return path.startsWith(TILE_DIR)
                && BASE_FILE_NAMES.contains(path.getFileName().toString());
        } catch (Exception e) {
            return false;
        }
    }

    private static String fileName(String filename) {
        int slash = Math.max(
            filename.lastIndexOf('/'),
            filename.lastIndexOf('\\')
        );
        return slash >= 0 ? filename.substring(slash + 1) : filename;
    }

    /**
     * Called before the base tile property files are parsed.
     *
     * @return true when the cache was applied and the property calls can be
     *         skipped.
     */
    private static synchronized boolean beginLoad() {
        if (!ENABLED) {
            return false;
        }

        refreshWorld();

        if (attempted) {
            return loaded;
        }

        attempted = true;
        loaded = loadCache();
        if (!loaded) {
            PzCoreLog.info("tile cache miss");
        }
        return loaded;
    }

    /** Called before mod tile definitions are parsed. */
    public static synchronized void save() {
        if (!ENABLED || loaded || !attempted || saved || tainted) {
            return;
        }

        refreshWorld();

        List<FileSig> current = scanBaseFiles();
        if (current.isEmpty()) {
            return;
        }

        try {
            List<String> images = currentTileImages();
            Map<String, List<String>> properties = currentProperties();

            if (images == null || properties == null) {
                return;
            }

            writeCache(current, images, properties);
            saved = true;
            PzCoreLog.info(
                "tile cache saved files=" + current.size()
                    + " images=" + images.size()
                    + " properties=" + properties.size()
            );
        } catch (Throwable t) {
            PzCoreLog.warn("tile cache save failed: " + t);
        }
    }

    private static void refreshWorld() {
        try {
            ensureReflection();
            Object world = worldInstanceField.get(null);

            if (world == cachedWorld) {
                return;
            }

            cachedWorld = world;
            attempted = false;
            loaded = false;
            saved = false;
            tainted = false;
        } catch (Throwable t) {
            PzCoreLog.warn("tile cache reflection failed: " + t);
        }
    }

    private static boolean loadCache() {
        if (!Files.isRegularFile(CACHE_FILE)) {
            return false;
        }

        try (DataInputStream in = new DataInputStream(
            Files.newInputStream(CACHE_FILE)
        )) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                PzCoreLog.warn("tile cache header mismatch");
                return false;
            }

            int fileCount = in.readInt();
            if (fileCount < 0 || fileCount > 4096) {
                PzCoreLog.warn("tile cache invalid file count " + fileCount);
                return false;
            }

            List<FileSig> files = new ArrayList<>(fileCount);
            for (int i = 0; i < fileCount; i++) {
                files.add(new FileSig(readString(in), in.readLong(), in.readLong()));
            }

            List<FileSig> current = scanBaseFiles();
            if (!sameFiles(files, current)) {
                PzCoreLog.warn(
                    "tile cache stale files=" + files.size() + "/" + current.size()
                );
                return false;
            }

            int imageCount = in.readInt();
            if (imageCount < 0 || imageCount > 1_000_000) {
                return false;
            }

            List<String> images = new ArrayList<>(imageCount);
            for (int i = 0; i < imageCount; i++) {
                images.add(readString(in));
            }

            int propertyCount = in.readInt();
            if (propertyCount < 0 || propertyCount > 1_000_000) {
                return false;
            }

            Map<String, List<String>> properties = new HashMap<>();
            for (int i = 0; i < propertyCount; i++) {
                String key = readString(in);
                int valueCount = in.readInt();
                if (valueCount < 0 || valueCount > 1_000_000) {
                    return false;
                }

                List<String> values = new ArrayList<>(valueCount);
                for (int j = 0; j < valueCount; j++) {
                    values.add(readString(in));
                }
                properties.put(key, values);
            }

            apply(images, properties);
            PzCoreLog.info(
                "tile cache hit files=" + files.size()
                    + " images=" + images.size()
                    + " properties=" + properties.size()
            );
            return true;
        } catch (Throwable t) {
            PzCoreLog.warn("tile cache load failed: " + t);
            return false;
        }
    }

    private static void apply(
        List<String> images,
        Map<String, List<String>> properties
    ) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, ArrayList<String>> current =
            (Map<String, ArrayList<String>>) propertyMapField.get(null);

        current.clear();
        for (var entry : properties.entrySet()) {
            current.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }

        @SuppressWarnings("unchecked")
        List<String> tileImages = (List<String>) tileImagesMethod.invoke(cachedWorld);
        tileImages.clear();
        tileImages.addAll(images);
    }

    private static void writeCache(
        List<FileSig> files,
        List<String> images,
        Map<String, List<String>> properties
    ) throws IOException {
        Path parent = CACHE_FILE.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path temp = Path.of(CACHE_FILE.toString() + ".tmp");

        try (DataOutputStream out = new DataOutputStream(
            Files.newOutputStream(temp)
        )) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(files.size());
            for (FileSig file : files) {
                writeString(out, file.path());
                out.writeLong(file.modified());
                out.writeLong(file.size());
            }

            out.writeInt(images.size());
            for (String image : images) {
                writeString(out, image);
            }

            out.writeInt(properties.size());
            for (var entry : properties.entrySet()) {
                writeString(out, entry.getKey());
                out.writeInt(entry.getValue().size());
                for (String value : entry.getValue()) {
                    writeString(out, value);
                }
            }
        }

        try {
            Files.move(
                temp, CACHE_FILE,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            );
        } catch (IOException ignored) {
            Files.move(temp, CACHE_FILE, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static List<FileSig> scanBaseFiles() {
        if (!Files.isDirectory(TILE_DIR)) {
            return List.of();
        }

        try (var stream = Files.walk(TILE_DIR, 2)) {
            return stream
                .filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".tiles"))
                .map(PzCoreTileCache::signature)
                .filter(java.util.Objects::nonNull)
                .sorted(Comparator.comparing(FileSig::path))
                .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static FileSig signature(Path path) {
        try {
            return new FileSig(
                path.toAbsolutePath().normalize().toString(),
                Files.getLastModifiedTime(path).toMillis(),
                Files.size(path)
            );
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean sameFiles(List<FileSig> cached, List<FileSig> current) {
        if (cached.size() != current.size()) {
            return false;
        }

        for (int i = 0; i < cached.size(); i++) {
            FileSig a = cached.get(i);
            FileSig b = current.get(i);
            if (!a.path().equals(b.path())
                || a.modified() != b.modified()
                || a.size() != b.size()) {
                return false;
            }
        }

        return true;
    }

    private static boolean isBaseFile(String filename) {
        try {
            Path path = Path.of(filename).toAbsolutePath().normalize();
            return path.startsWith(GAME_DIR);
        } catch (Exception e) {
            return false;
        }
    }

    private static List<String> currentTileImages() throws Exception {
        @SuppressWarnings("unchecked")
        List<String> images = (List<String>) tileImagesMethod.invoke(cachedWorld);
        return new ArrayList<>(images);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> currentProperties() throws Exception {
        Map<String, ArrayList<String>> current =
            (Map<String, ArrayList<String>>) propertyMapField.get(null);
        Map<String, List<String>> copy = new HashMap<>(current.size());

        for (var entry : current.entrySet()) {
            copy.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }

        return copy;
    }

    private static void ensureReflection() throws Exception {
        if (worldInstanceField != null) {
            return;
        }

        Class<?> world = Class.forName("zombie.iso.IsoWorld");
        worldInstanceField = world.getField("instance");
        propertyMapField = world.getField("PropertyValueMap");
        tileImagesMethod = world.getMethod("getTileImageNames");
    }

    private static void writeString(DataOutputStream out, String value)
        throws IOException {
        byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > 64 * 1024 * 1024) {
            throw new IOException("invalid tile cache string length");
        }

        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    private record FileSig(String path, long modified, long size) {}
}
