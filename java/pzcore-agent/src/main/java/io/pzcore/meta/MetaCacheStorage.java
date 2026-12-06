package io.pzcore.meta;


import io.pzcore.agent.PzCoreLog;
import io.pzcore.meta.PzCoreMetaCache.Header;
import io.pzcore.cache.CacheStore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static io.pzcore.meta.MetaReflect.*;
import static io.pzcore.meta.PzCoreMetaCache.MAGIC;
import static io.pzcore.meta.PzCoreMetaCache.VERSION;
import static io.pzcore.meta.MetaCacheIO.*;

public final class MetaCacheStorage {
    private static final Path CACHE_DIR = CacheStore.cache();
    private static final String WORLDGEN = "zombie.iso.worldgen.WorldGenParams";

    /**
     * Keeps one cache per existing save: every save you still have gets its
     * own file, so switching saves never rebuilds another save's grid.
     *
     * -Dpzcore.metacache.keep=N limits how many saves keep a cache; 0 (the
     * default) keeps every existing save.
     */
    public static void pruneCaches() {
        int keep = Math.max(0, Integer.getInteger("pzcore.metacache.keep", 0));
        try {
            if (!Files.isDirectory(CACHE_DIR)) {
                return;
            }

            Map<String, List<Path>> bySave = new LinkedHashMap<>();
            int removed = 0;
            try (var stream = Files.list(CACHE_DIR)) {
                for (var it = stream.iterator(); it.hasNext();) {
                    Path path = it.next();
                    String name = path.getFileName().toString();
                    if (!name.startsWith("meta-grid-") || !name.endsWith(".bin")) {
                        continue;
                    }
                    Header header = readHeader(path);
                    boolean stale = header == null
                        || header.version < VERSION
                        || (header.savePath != null
                            && !Files.isDirectory(Path.of(header.savePath)));
                    if (stale) {
                        Files.deleteIfExists(path);
                        removed++;
                        continue;
                    }

                    // Legacy files without a recorded save share one bucket.
                    String save = header.savePath == null
                        ? ""
                        : normalizeSavePath(header.savePath);
                    bySave.computeIfAbsent(save, key -> new ArrayList<>()).add(path);
                }
            }

            // A save with several map seeds: keep only its newest cache.
            List<Path> newestPerSave = new ArrayList<>();
            for (List<Path> paths : bySave.values()) {
                paths.sort(
                    Comparator.comparingLong(MetaCacheStorage::mtime).reversed()
                );
                newestPerSave.add(paths.get(0));
                for (int i = 1; i < paths.size(); i++) {
                    Files.deleteIfExists(paths.get(i));
                    removed++;
                }
            }

            if (keep > 0 && newestPerSave.size() > keep) {
                newestPerSave.sort(
                    Comparator.comparingLong(MetaCacheStorage::mtime).reversed()
                );
                for (int i = keep; i < newestPerSave.size(); i++) {
                    Files.deleteIfExists(newestPerSave.get(i));
                    removed++;
                }
                newestPerSave = newestPerSave.subList(0, keep);
            }

            if (removed > 0) {
                PzCoreLog.info(
                    "meta cache pruned saves=" + newestPerSave.size()
                        + " keep=" + (keep == 0 ? "all" : keep)
                        + " removed=" + removed
                );
            }
        } catch (Throwable t) {
            PzCoreLog.warn("meta cache prune failed: " + t);
        }
    }
    public static long mtime(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (Exception e) {
            return 0L;
        }
    }
    public static Header readHeader(Path path) {
        try (DataInputStream in = new DataInputStream(
            new BufferedInputStream(Files.newInputStream(path), 1 << 16)
        )) {
            if (in.readInt() != MAGIC) {
                return null;
            }
            int version = in.readInt();
            in.readLong(); // signature
            for (int i = 0; i < 6; i++) {
                in.readInt(); // width/height/minX/minY/maxX/maxY
            }
            String savePath = version >= 2 ? readNullableString(in) : null;
            return new Header(version, savePath);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Path newestCache() throws Exception {
        if (!Files.isDirectory(CACHE_DIR)) {
            return null;
        }

        Path best = null;
        long bestMillis = -1L;
        try (var stream = Files.list(CACHE_DIR)) {
            for (var it = stream.iterator(); it.hasNext();) {
                Path path = it.next();
                String name = path.getFileName().toString();
                if (!name.startsWith("meta-grid-") || !name.endsWith(".bin")) {
                    continue;
                }
                Header header = readHeader(path);
                if (header == null || header.version < VERSION
                    || (header.savePath != null
                        && !Files.isDirectory(Path.of(header.savePath)))) {
                    Files.deleteIfExists(path);
                    continue;
                }
                long millis = mtime(path);
                if (millis > bestMillis) {
                    bestMillis = millis;
                    best = path;
                }
            }
        }
        return best;
    }

    public static String currentSavePath() {
        try {
            Object fs = staticGet(
                Class.forName("zombie.ZomboidFileSystem"), "instance"
            );
            if (fs == null) {
                return null;
            }
            Object dir = call(fs, "getCurrentSaveDir");
            if (dir != null && !String.valueOf(dir).isBlank()) {
                return String.valueOf(dir);
            }
            Object file = call(fs, "getFileNameInCurrentSave", "map_meta.bin");
            if (file == null) {
                return null;
            }
            Path parent = Path.of(String.valueOf(file)).getParent();
            return parent == null ? null : parent.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * One cache per save, plus the seed/map signature.
     *
     * The seed alone is not a save identity: the tutorial and a normal save
     * can share the same map seed, which used to overwrite one shared file.
     */
    public static Path cacheFile() {
        return CACHE_DIR.resolve(
            "meta-grid-" + saveKey() + "-" + seedKey() + ".bin"
        );
    }

    /** Pre-per-save name, kept only to migrate a cache that still matches. */
    public static Path legacyCacheFile() {
        return CACHE_DIR.resolve("meta-grid-" + seedKey() + ".bin");
    }

    /** True when an old seed-only cache belongs to the save being loaded. */
    public static boolean legacyMatchesCurrentSave(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return false;
        }
        Header header = readHeader(path);
        if (header == null || header.version < VERSION) {
            return false;
        }
        if (header.savePath == null) {
            return true;
        }
        String current = currentSavePath();
        return current != null
            && normalizeSavePath(header.savePath)
                .equals(normalizeSavePath(current));
    }

    private static String seedKey() {
        try {
            Object gen = staticGet(Class.forName(WORLDGEN), "INSTANCE");
            if (gen != null) {
                long seed = ((Number) call(gen, "getSeed")).longValue();
                String seedString = String.valueOf(call(gen, "getSeedString"));
                return Long.toHexString(seed)
                    + "-" + Integer.toHexString(seedString.hashCode());
            }
        } catch (Throwable ignored) {
            // Fall back to a shared key for this process.
        }
        return "default";
    }

    private static String normalizeSavePath(String savePath) {
        try {
            return Path.of(savePath)
                .toAbsolutePath()
                .normalize()
                .toString()
                .replace('\\', '/')
                .toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            return savePath.replace('\\', '/').toLowerCase(Locale.ROOT);
        }
    }

    private static String saveKey() {
        String savePath = currentSavePath();
        if (savePath == null || savePath.isBlank()) {
            return "nosave";
        }

        String normalized = normalizeSavePath(savePath);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(normalized.getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(12);
            for (int i = 0; i < 6; i++) {
                key.append(String.format("%02x", digest[i]));
            }
            return key.toString();
        } catch (Throwable t) {
            return Integer.toHexString(normalized.hashCode());
        }
    }

}



