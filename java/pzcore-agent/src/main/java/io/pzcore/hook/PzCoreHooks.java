package io.pzcore.hook;


import io.pzcore.agent.PzCoreLog;
import io.pzcore.ffi.PzCoreFFI;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runtime hooks installed into zombie.iso.IsoChunk.
 *
 * SafeRead is replaced by {@link #safeRead(int, int, ByteBuffer)}. It mirrors
 * the stock method (read lock, save fallback, buffer reuse) but may serve the
 * chunk from the native cache. Any native failure falls back to the stock Java
 * file read instead of escaping into the game.
 *
 * SafeWrite keeps its stock body. Before the write lock is released, the hook
 * clears the old entry and caches the exact bytes that were just saved, so a
 * reload does not have to read the file again.
 */
public final class PzCoreHooks {
    private static final int MAX_CHUNK_BYTES = 8 * 1024 * 1024;
    private static final long STATS_INTERVAL_MS = 60_000L;

    /**
     * Off-heap scratch buffer. FFM downcalls reject heap segments
     * (MemorySegment.ofArray), which is what broke the first chunk test.
     */
    private static final ThreadLocal<MemorySegment> SCRATCH =
        ThreadLocal.withInitial(() -> Arena.ofAuto().allocate(MAX_CHUNK_BYTES));

    private static final AtomicBoolean ATTACHED = new AtomicBoolean();
    private static final AtomicBoolean ERROR_LOGGED = new AtomicBoolean();
    private static final AtomicLong LAST_STATS =
        new AtomicLong(System.currentTimeMillis());

    private static volatile boolean enabled =
        !Boolean.getBoolean("pzcore.chunkCache.disabled");

    private static volatile Method refGetFilename;
    private static volatile Method refAcquireLock;
    private static volatile Method refReleaseLock;
    private static volatile Method refLockForReading;
    private static volatile Method refUnlockForReading;
    private static volatile Method refGetFileInCurrentSave;
    private static volatile Object refChunkMap;
    private static volatile Object refFileSystem;

    private PzCoreHooks() {}

    /**
     * Replacement for IsoChunk.SafeRead.
     *
     * The original method is replaced, so this must own both the cached and the
     * stock disk paths, including the per-chunk read lock.
     */
    public static ByteBuffer safeRead(int wx, int wy, ByteBuffer fallback)
        throws IOException {
        if (ATTACHED.compareAndSet(false, true)) {
            PzCoreLog.attachGame();
        }

        ensureReflection();

        Object lock;
        try {
            lock = refAcquireLock.invoke(null, wx, wy);
        } catch (Throwable t) {
            throw new RuntimeException("PzCore acquireLock failed", t);
        }

        try {
            try {
                refLockForReading.invoke(lock);
            } catch (Throwable t) {
                throw new RuntimeException("PzCore lockForReading failed", t);
            }

            try {
                File file;
                try {
                    file = chunkFile(wx, wy);
                } catch (Exception e) {
                    throw new IOException("PzCore chunk path lookup failed", e);
                }
                requireFile(file, wx, wy);

                if (enabled) {
                    try {
                        ByteBuffer cached = nativeRead(file, wx, wy, fallback);
                        maybeLogStats();
                        if (cached != null) {
                            return cached;
                        }
                    } catch (Throwable t) {
                        // Never break chunk loading because of the cache.
                        enabled = false;
                        if (ERROR_LOGGED.compareAndSet(false, true)) {
                            PzCoreLog.warn(
                                "chunk cache disabled after native failure: " + t
                            );
                        }
                    }
                }

                return javaRead(file, fallback);
            } finally {
                try {
                    refUnlockForReading.invoke(lock);
                } catch (Throwable ignored) {
                    // Keep the stock failure path.
                }
            }
        } finally {
            try {
                refReleaseLock.invoke(null, lock);
            } catch (Throwable ignored) {
                // Keep the stock failure path.
            }
        }
    }

    public static void invalidateCachedChunk(int wx, int wy) {
        if (!enabled) {
            return;
        }

        try {
            PzCoreFFI.chunkCacheInvalidate(wx, wy);
        } catch (Throwable t) {
            if (ERROR_LOGGED.compareAndSet(false, true)) {
                PzCoreLog.warn("chunk cache invalidate failed: " + t);
            }
        }
    }

    /**
     * Called from IsoChunk.SafeWrite while the chunk write lock is still held,
     * after the file has been written and closed.
     *
     * Keeping the exact serialized bytes avoids a disk read when the chunk is
     * loaded again. The old entry is dropped first, and the file length must
     * match the buffer being saved, so a failed/partial write is never cached.
     */
    public static void onChunkWritten(int wx, int wy, ByteBuffer bb) {
        if (!enabled) {
            return;
        }

        try {
            PzCoreFFI.chunkCacheInvalidate(wx, wy);

            if (bb == null || !bb.hasArray()) {
                return;
            }

            int length = bb.position();
            if (length <= 0 || length > MAX_CHUNK_BYTES) {
                return;
            }

            ensureReflection();

            File file;
            try {
                file = chunkFile(wx, wy);
            } catch (Exception e) {
                return;
            }

            if (file == null || !file.isFile() || file.length() != length) {
                return;
            }

            MemorySegment scratch = SCRATCH.get();
            MemorySegment.copy(
                bb.array(), 0, scratch, ValueLayout.JAVA_BYTE, 0, length
            );

            int rc = PzCoreFFI.chunkCachePut(
                scopeOf(file), wx, wy, scratch, length
            );
            if (rc != 0 && ERROR_LOGGED.compareAndSet(false, true)) {
                PzCoreLog.warn("chunk cache put rejected rc=" + rc);
            }
        } catch (Throwable t) {
            if (ERROR_LOGGED.compareAndSet(false, true)) {
                PzCoreLog.warn("chunk cache put failed: " + t);
            }
        }
    }

    private static ByteBuffer nativeRead(
        File file,
        int wx,
        int wy,
        ByteBuffer fallback
    ) {
        MemorySegment scratch = SCRATCH.get();
        long scope = scopeOf(file);

        int length = PzCoreFFI.chunkCacheGet(
            scope, wx, wy, scratch, MAX_CHUNK_BYTES
        );

        if (length == -1) {
            length = PzCoreFFI.chunkReadCached(
                scope,
                wx,
                wy,
                file.getAbsolutePath(),
                scratch,
                MAX_CHUNK_BYTES
            );
        }

        if (length <= 0) {
            return null;
        }

        ByteBuffer buffer = ensureCapacity(fallback, length);
        buffer.clear();
        MemorySegment.copy(
            scratch, ValueLayout.JAVA_BYTE, 0, buffer.array(), 0, length
        );
        buffer.limit(length);
        return buffer;
    }

    private static File chunkFile(int wx, int wy) throws Exception {
        File file = (File) refGetFilename.invoke(refChunkMap, wx, wy);
        if (file != null) {
            return file;
        }

        return (File) refGetFileInCurrentSave.invoke(
            refFileSystem, wx + File.separator + wy + ".bin"
        );
    }

    private static void requireFile(File file, int wx, int wy)
        throws IOException {
        if (file == null) {
            throw new IOException("PzCore: no chunk file for " + wx + "," + wy);
        }
    }

    private static ByteBuffer javaRead(File file, ByteBuffer fallback)
        throws IOException {
        ByteBuffer buffer = fallback;

        try (FileInputStream in = new FileInputStream(file)) {
            buffer = ensureCapacity(buffer, (int) file.length());
            buffer.clear();
            int length = in.read(buffer.array());
            buffer.limit(Math.max(length, 0));
        }

        return buffer;
    }

    private static ByteBuffer ensureCapacity(ByteBuffer buffer, int capacity) {
        if (buffer == null || buffer.capacity() < capacity) {
            return ByteBuffer.allocate(bufferSize(capacity));
        }

        return buffer;
    }

    private static int bufferSize(int size) {
        long rounded = ((long) size + 65536L - 1L) / 65536L * 65536L;
        return (int) Math.min(Integer.MAX_VALUE, rounded);
    }

    /**
     * Identifies the map/save directory. The native cache is persistent for
     * the process, so keys must not collide when a different save is loaded.
     */
    private static long scopeOf(File file) {
        File parent = file.getParentFile();
        File mapDir = parent == null ? null : parent.getParentFile();
        File root = mapDir != null ? mapDir : parent != null ? parent : file;

        long hash = 0xcbf29ce484222325L;
        String key = root.getAbsolutePath();

        for (int i = 0; i < key.length(); i++) {
            hash ^= key.charAt(i);
            hash *= 0x100000001b3L;
        }

        return hash;
    }

    private static synchronized void ensureReflection() {
        if (refAcquireLock != null) {
            return;
        }

        try {
            Class<?> chunk = Class.forName("zombie.iso.IsoChunk");
            Class<?> lockType = Class.forName("zombie.iso.IsoChunk$ChunkLock");

            Method acquire = chunk.getDeclaredMethod(
                "acquireLock", int.class, int.class
            );
            Method release = chunk.getDeclaredMethod("releaseLock", lockType);
            Method lockRead = lockType.getMethod("lockForReading");
            Method unlockRead = lockType.getMethod("unlockForReading");

            acquire.setAccessible(true);
            release.setAccessible(true);
            lockRead.setAccessible(true);
            unlockRead.setAccessible(true);

            Class<?> filenames = Class.forName("zombie.ChunkMapFilenames");
            Object chunkMap = filenames.getField("instance").get(null);
            Method getFilename = filenames.getMethod(
                "getFilename", int.class, int.class
            );

            Class<?> fileSystem = Class.forName("zombie.ZomboidFileSystem");
            Object fileSystemInstance = fileSystem.getField("instance").get(null);
            Method getFileInCurrentSave = fileSystem.getMethod(
                "getFileInCurrentSave", String.class
            );

            refAcquireLock = acquire;
            refReleaseLock = release;
            refLockForReading = lockRead;
            refUnlockForReading = unlockRead;
            refChunkMap = chunkMap;
            refGetFilename = getFilename;
            refFileSystem = fileSystemInstance;
            refGetFileInCurrentSave = getFileInCurrentSave;
        } catch (Throwable t) {
            throw new IllegalStateException("PzCore reflection init failed", t);
        }
    }

    private static void maybeLogStats() {
        long now = System.currentTimeMillis();
        long last = LAST_STATS.get();

        if (now - last < STATS_INTERVAL_MS) {
            return;
        }

        if (!LAST_STATS.compareAndSet(last, now)) {
            return;
        }

        try {
            long[] stats = PzCoreFFI.chunkCacheStats();
            PzCoreLog.info(
                "chunk cache hits=" + stats[0]
                    + " misses=" + stats[1]
                    + " prefetched=" + stats[2]
                    + " saved=" + stats[5]
                    + " bytes=" + stats[3]
                    + " entries=" + stats[4]
            );
        } catch (Throwable ignored) {
            // Stats are optional.
        }
    }

    /**
     * True when the save's mod set differs from the loaded set only by
     * PzCore. PzCore is a JVM agent plus menu Lua and adds no world content,
     * so PZ's full Lua/registry reset is unnecessary. Skipping it makes
     * Continue instant for saves created before the mod was enabled.
     */
    private static volatile long worldStreamerWaitStart;

    /** Reset the bounded WorldStreamer wait window at each load. */
    public static void resetWorldStreamerWait() { worldStreamerWaitStart = 0L; }

    /**
     * Replacement for {@code WorldStreamer.isBusy()} in the load loop.
     *
     * <p>Takes the streamer instance as an argument so it is stack-compatible
     * with the instance call it replaces (a static {@code ()Z} replacement
     * would leave the receiver on the stack and corrupt the method).
     *
     * <p>Waits fully by default: cutting the wait short left the player spawn
     * square null ({@code can't create player ... because the square is null}).
     * A cap is opt-in with {@code -Dpzcore.worldstreamer.timeoutMs=N}; a full
     * skip is {@code -Dpzcore.worldstreamer.skip=true}.
     */
    public static boolean worldStreamerBusy(Object streamer) {
        if (Boolean.getBoolean("pzcore.worldstreamer.skip")) return false;
        if (streamer == null) return false;
        long timeoutMs = Long.getLong("pzcore.worldstreamer.timeoutMs", 0L);
        if (timeoutMs > 0L) {
            long now = System.nanoTime();
            if (worldStreamerWaitStart == 0L) worldStreamerWaitStart = now;
            if ((now - worldStreamerWaitStart) / 1_000_000L > timeoutMs) return false;
        }
        try {
            return Boolean.TRUE.equals(
                streamer.getClass().getMethod("isBusy").invoke(streamer)
            );
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Fail-safe snapshot of a map that asset threads may mutate concurrently.
     *
     * <p>{@code Texture.collectAllIcons} iterates the shared texture table
     * while texture loading inserts into it, which throws
     * {@link java.util.ConcurrentModificationException} and aborts the whole
     * icon pass. Copy-retry keeps the pass working; the copy itself is the
     * only part that can race, so it is retried and degrades to no icons.
     */
    public static java.util.Set<java.util.Map.Entry<Object, Object>> snapshotEntries(
        java.util.Map<Object, Object> map
    ) {
        if (map == null) {
            return java.util.Set.of();
        }
        if (!Boolean.parseBoolean(
            System.getProperty("pzcore.textureicon.snapshot", "true")
        )) {
            return map.entrySet();
        }
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                return new java.util.HashMap<>(map).entrySet();
            } catch (java.util.ConcurrentModificationException ignored) {
                // Asset threads are inserting textures; retry the copy.
            }
        }
        return java.util.Set.of();
    }

    /** Legacy vehicle-DB player migration; can be slow on saves without map_p.bin. */
    public static void importPlayersFromVehiclesDB(Object playerDb) {
        boolean skip = Boolean.parseBoolean(System.getProperty("pzcore.playerimport.skip", "true"));
        PzCoreLog.info("player import hook called skip=" + skip);
        if (skip) {
            return;
        }
        try {
            playerDb.getClass().getMethod("importPlayersFromVehiclesDB").invoke(playerDb);
        } catch (Throwable t) {
            PzCoreLog.warn("importPlayersFromVehiclesDB failed: " + t);
        }
    }

    public static boolean shouldSkipLuaReset(Object activeMods) {
        try {
            Field idField = activeMods.getClass().getDeclaredField("id");
            idField.setAccessible(true);
            String id = String.valueOf(idField.get(activeMods));
            if (!"currentGame".equalsIgnoreCase(id)) {
                // Mod-selector edits and other sets keep the stock reset.
                return false;
            }

            Field loadedField = activeMods.getClass().getDeclaredField("s_loaded");
            loadedField.setAccessible(true);
            Object loaded = loadedField.get(null);
            if (loaded == null) {
                return false;
            }

            Method modsMethod = activeMods.getClass().getMethod("getMods");
            List<String> saveMods = toList((List<?>) modsMethod.invoke(activeMods));
            List<String> loadedMods = toList((List<?>) modsMethod.invoke(loaded));
            if (saveMods.equals(loadedMods)) {
                // The stock comparison would already return false, so there
                // is nothing to skip. Leave the decision to the stock code.
                return false;
            }

            // Non-PzCore differences still require a reset.
            return stripPzCore(saveMods).equals(stripPzCore(loadedMods));
        } catch (Throwable t) {
            return false;
        }
    }

    private static List<String> toList(List<?> mods) {
        List<String> result = new ArrayList<>(mods.size());
        for (Object mod : mods) {
            result.add(String.valueOf(mod));
        }
        return result;
    }

    private static List<String> stripPzCore(List<String> mods) {
        List<String> result = new ArrayList<>(mods.size());
        for (String id : mods) {
            if (!"PzCore".equalsIgnoreCase(id)) {
                result.add(id);
            }
        }
        return result;
    }
}
