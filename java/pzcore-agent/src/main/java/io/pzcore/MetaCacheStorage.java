package io.pzcore;

import io.pzcore.PzCoreMetaCache.Header;
import io.pzcore.cache.CacheStore;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static io.pzcore.meta.MetaReflect.*;
import static io.pzcore.PzCoreMetaCache.MAGIC;
import static io.pzcore.PzCoreMetaCache.VERSION;
import static io.pzcore.MetaCacheIO.*;

public final class MetaCacheStorage {
    private static final Path CACHE_DIR = CacheStore.cache();
    private static final String WORLDGEN = "zombie.iso.worldgen.WorldGenParams";

    public static void pruneCaches() {
        int keep = Math.max(1, Integer.getInteger("pzcore.metacache.keep", 3));
        try {
            if (!Files.isDirectory(CACHE_DIR)) {
                return;
            }
            List<Path> valid = new ArrayList<>();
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
                    valid.add(path);
                }
            }
            if (valid.size() > keep) {
                valid.sort(Comparator.comparingLong(MetaCacheStorage::mtime).reversed());
                for (int i = keep; i < valid.size(); i++) {
                    Files.deleteIfExists(valid.get(i));
                    removed++;
                }
            }
            if (removed > 0) {
                PzCoreLog.info(
                    "meta cache pruned keep=" + keep + " removed=" + removed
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

    public static Path cacheFile() {        String key = "default";
        try {
            Object gen = staticGet(Class.forName(WORLDGEN), "INSTANCE");
            if (gen != null) {
                long seed = ((Number) call(gen, "getSeed")).longValue();
                String seedString = String.valueOf(call(gen, "getSeedString"));
                key = Long.toHexString(seed) + "-" + Integer.toHexString(seedString.hashCode());
            }
        } catch (Throwable ignored) {
            // Fall back to a shared file for this process.
        }
        return CACHE_DIR.resolve("meta-grid-" + key + ".bin");
    }

}



