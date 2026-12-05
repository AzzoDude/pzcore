package io.pzcore.cache;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Central location for generated caches.
 *
 * The installed agent and the log live directly in Zomboid/PzCore; generated
 * data lives under Zomboid/PzCore/cache so the install folder stays small.
 * Older versions wrote caches next to the jar; migrate those once.
 */
public final class CacheStore {
    private static final Path ROOT = Path.of(
        System.getProperty("user.home"), "Zomboid", "PzCore"
    );
    private static final Path CACHE = ROOT.resolve("cache");

    private CacheStore() {}

    public static Path root() {
        return ROOT;
    }

    public static Path cache() {
        try {
            Files.createDirectories(CACHE);
        } catch (IOException ignored) {
            // Callers handle a missing directory as a cache miss.
        }
        return CACHE;
    }

    public static Path file(String name) {
        return cache().resolve(name);
    }

    /** Moves caches written by older builds out of the install root. */
    public static void migrateLegacy() {
        try {
            if (!Files.isDirectory(ROOT)) {
                return;
            }
            Files.createDirectories(CACHE);
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(ROOT)) {
                for (Path path : stream) {
                    String name = path.getFileName().toString();
                    if (!name.endsWith(".bin")) {
                        continue;
                    }
                    if (!name.equals("tile-props.bin")
                        && !name.startsWith("meta-grid-")) {
                        continue;
                    }
                    Path target = CACHE.resolve(name);
                    try {
                        Files.move(
                            path, target,
                            StandardCopyOption.REPLACE_EXISTING
                        );
                    } catch (IOException ignored) {
                        // A cache that cannot move is rebuilt later.
                    }
                }
            }
        } catch (IOException ignored) {
            // Best effort; the cache is optional.
        }
    }
}
