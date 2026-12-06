package io.pzcore.meta;

import io.pzcore.meta.PzCoreMetaCache.*;
import java.nio.file.*;
import java.util.*;
import static io.pzcore.meta.MetaReflect.*;

public final class MetaSignature {
    private static final String WORLDGEN = "zombie.iso.worldgen.WorldGenParams";
    private static final String ISOLOT = "zombie.iso.IsoLot";
    public static long signature() {
        try {
            long hash = 1469598103934665603L;

            Object core = callStatic(Class.forName("zombie.core.Core"), "getInstance");
            if (core != null) {
                hash = mix(hash, String.valueOf(call(core, "getGameVersion")));
            }

            Object gen = staticGet(Class.forName(WORLDGEN), "INSTANCE");
            if (gen != null) {
                hash = mix(hash, String.valueOf(call(gen, "getSeed")));
                hash = mix(hash, String.valueOf(call(gen, "getSeedString")));
                hash = mix(hash, String.valueOf(call(gen, "getMinXCell")));
                hash = mix(hash, String.valueOf(call(gen, "getMinYCell")));
                hash = mix(hash, String.valueOf(call(gen, "getMaxXCell")));
                hash = mix(hash, String.valueOf(call(gen, "getMaxYCell")));
            }

            Object mapFiles = staticGet(Class.forName(ISOLOT), "MapFiles");
            if (!(mapFiles instanceof List<?> list) || list.isEmpty()) {
                return 0L;
            }
            hash = mix(hash, Integer.toString(list.size()));

            List<MapMeta> metas = new ArrayList<>(list.size());
            List<Stat> stats = new ArrayList<>();
            for (Object mapFilesEntry : list) {
                MapMeta meta = new MapMeta();
                meta.dir = String.valueOf(get(mapFilesEntry, "mapDirectoryAbsolutePath"));
                meta.priority = intField(mapFilesEntry, "priority");
                Object names = get(mapFilesEntry, "infoFileNames");
                Object headers = get(mapFilesEntry, "infoHeaders");
                if (names instanceof Map<?, ?> map && headers instanceof Map<?, ?> headerMap) {
                    List<String> keys = new ArrayList<>();
                    for (Object key : headerMap.keySet()) {
                        keys.add(String.valueOf(key));
                    }
                    keys.sort(String::compareTo);
                    meta.stats = new ArrayList<>(keys.size());
                    for (String key : keys) {
                        Stat stat = new Stat();
                        stat.key = key;
                        stat.path = String.valueOf(map.get(key));
                        meta.stats.add(stat);
                        stats.add(stat);
                    }
                }
                metas.add(meta);
            }

            // Four thousand stat calls dominate the signature. Run them in
            // parallel; the mixing below stays in the original order.
            parallelFor(stats.size(), buildWorkers(), i -> {
                Stat stat = stats.get(i);
                try {
                    Path file = Path.of(stat.path);
                    stat.size = Files.size(file);
                    stat.mtime = Files.getLastModifiedTime(file).toMillis();
                    stat.ok = true;
                } catch (Exception ignored) {
                    stat.ok = false;
                }
            });

            for (MapMeta meta : metas) {
                hash = mix(hash, meta.dir);
                hash = mix(hash, Integer.toString(meta.priority));
                if (meta.stats == null) {
                    continue;
                }
                for (Stat stat : meta.stats) {
                    hash = mix(hash, stat.key);
                    hash = mix(hash, stat.path);
                    if (stat.ok) {
                        hash = mix(hash, Long.toString(stat.size));
                        hash = mix(hash, Long.toString(stat.mtime));
                    } else {
                        hash = mix(hash, "?");
                    }
                }
            }
            return hash;
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static long mix(long hash, String value) {
        hash ^= value.hashCode();
        return hash * 1099511628211L;
    }

    // ------------------------------------------------------------------
    // Reflection helpers
    // ------------------------------------------------------------------


}


