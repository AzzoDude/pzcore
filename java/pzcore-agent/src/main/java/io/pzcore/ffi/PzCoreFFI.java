package io.pzcore.ffi;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

public final class PzCoreFFI {
    public static final int ABI_VERSION = 2;

    private static final Linker LINKER = Linker.nativeLinker();
    private static final Arena ARENA = Arena.ofShared();

    private static final MethodHandle ABI;
    private static final MethodHandle PLUGIN_COUNT;
    private static final MethodHandle PLUGIN_DESCRIBE;

    private static final MethodHandle LOAD_START;
    private static final MethodHandle LOAD_PAUSE;
    private static final MethodHandle LOAD_RESUME;
    private static final MethodHandle LOAD_STATS;
    private static final MethodHandle LOAD_PATH_SCOPE;

    private static final MethodHandle CHUNK_CACHE_GET;
    private static final MethodHandle CHUNK_READ_CACHED;
    private static final MethodHandle CHUNK_CACHE_PUT;
    private static final MethodHandle CHUNK_CACHE_INVALIDATE;
    private static final MethodHandle CHUNK_CACHE_STATS;
    private static final MethodHandle MAPZONES_PARSE;

    static {
        Path dll = NativeLoader.extract();
        SymbolLookup lookup = SymbolLookup.libraryLookup(dll, ARENA);

        ABI = LINKER.downcallHandle(
            lookup.find("pzcore_abi_version").orElseThrow(),
            FunctionDescriptor.of(ValueLayout.JAVA_INT)
        );

        PLUGIN_COUNT = LINKER.downcallHandle(
            lookup.find("pzcore_plugin_count").orElseThrow(),
            FunctionDescriptor.of(ValueLayout.JAVA_INT)
        );

        PLUGIN_DESCRIBE = LINKER.downcallHandle(
            lookup.find("pzcore_plugin_describe").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT
            )
        );

        LOAD_START = LINKER.downcallHandle(
            lookup.find("pzcore_load_start").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS
            )
        );

        LOAD_PAUSE = LINKER.downcallHandle(
            lookup.find("pzcore_load_pause").orElseThrow(),
            FunctionDescriptor.of(ValueLayout.JAVA_INT)
        );

        LOAD_RESUME = LINKER.downcallHandle(
            lookup.find("pzcore_load_resume").orElseThrow(),
            FunctionDescriptor.of(ValueLayout.JAVA_INT)
        );

        LOAD_STATS = LINKER.downcallHandle(
            lookup.find("pzcore_load_stats").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS
            )
        );

        LOAD_PATH_SCOPE = LINKER.downcallHandle(
            lookup.find("pzcore_load_path_scope").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_LONG,
                ValueLayout.ADDRESS
            )
        );

        CHUNK_CACHE_GET = LINKER.downcallHandle(
            lookup.find("pzcore_chunk_cache_get").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_LONG,
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT
            )
        );

        CHUNK_READ_CACHED = LINKER.downcallHandle(
            lookup.find("pzcore_chunk_read_cached").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_LONG,
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT
            )
        );

        CHUNK_CACHE_PUT = LINKER.downcallHandle(
            lookup.find("pzcore_chunk_cache_put").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_LONG,
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT
            )
        );

        CHUNK_CACHE_INVALIDATE = LINKER.downcallHandle(
            lookup.find("pzcore_chunk_cache_invalidate").orElseThrow(),
            FunctionDescriptor.ofVoid(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT
            )
        );

        CHUNK_CACHE_STATS = LINKER.downcallHandle(
            lookup.find("pzcore_chunk_cache_stats").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS
            )
        );

        MethodHandle mapzonesParse = null;
        try {
            mapzonesParse = LINKER.downcallHandle(
                lookup.find("pzcore_mapzones_parse").orElseThrow(),
                FunctionDescriptor.of(
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS,
                    ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT
                )
            );
        } catch (Throwable ignored) {
            // Older native DLL without map-zones parser.
        }
        MAPZONES_PARSE = mapzonesParse;
    }

    private PzCoreFFI() {}

    public static int abiVersion() {
        try {
            return (int) ABI.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static int pluginCount() {
        try {
            return (int) PLUGIN_COUNT.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static String[] plugins() {
        int count = pluginCount();
        String[] result = new String[Math.max(count, 0)];

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buffer = arena.allocate(128);

            for (int i = 0; i < result.length; i++) {
                int length = pluginDescribe(i, buffer, 128);
                if (length < 0) {
                    result[i] = "plugin#" + i + " err=" + length;
                    continue;
                }

                result[i] = buffer.reinterpret(length + 1L).getString(0);
            }
        }

        return result;
    }

    private static int pluginDescribe(
        int index,
        MemorySegment out,
        int capacity
    ) {
        try {
            return (int) PLUGIN_DESCRIBE.invokeExact(index, out, capacity);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static int loadStart(String gameDir, String homeDir) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment game = arena.allocateFrom(gameDir);
            MemorySegment home = arena.allocateFrom(homeDir);
            return (int) LOAD_START.invokeExact(game, home);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static int loadPause() {
        try {
            return (int) LOAD_PAUSE.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static int loadResume() {
        try {
            return (int) LOAD_RESUME.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    /** [0] chunks, [1] chunk bytes, [2] files, [3] file bytes, [4] map ms, [5] media ms. */
    public static long[] loadStats() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(ValueLayout.JAVA_LONG, 6);
            int rc = (int) LOAD_STATS.invokeExact(out);
            if (rc != 0) {
                throw new IllegalStateException("load stats failed: " + rc);
            }

            long[] result = new long[6];
            for (int i = 0; i < 6; i++) {
                result[i] = out.getAtIndex(ValueLayout.JAVA_LONG, i);
            }
            return result;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static long loadPathScope(String path) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cPath = arena.allocateFrom(path);
            return (long) LOAD_PATH_SCOPE.invokeExact(cPath);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    /** @return bytes copied, -1 on cache miss, or another negative error. */
    public static int chunkCacheGet(
        long scope,
        int wx,
        int wy,
        MemorySegment out,
        int length
    ) {
        try {
            return (int) CHUNK_CACHE_GET.invokeExact(scope, wx, wy, out, length);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    /** Read through the native cache; returns bytes copied or a negative error. */
    public static int chunkReadCached(
        long scope,
        int wx,
        int wy,
        String path,
        MemorySegment out,
        int length
    ) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cPath = arena.allocateFrom(path);
            return (int) CHUNK_READ_CACHED.invokeExact(
                scope, wx, wy, cPath, out, length
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static int chunkCachePut(
        long scope,
        int wx,
        int wy,
        MemorySegment data,
        int length
    ) {
        try {
            return (int) CHUNK_CACHE_PUT.invokeExact(scope, wx, wy, data, length);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static void chunkCacheInvalidate(int wx, int wy) {
        try {
            CHUNK_CACHE_INVALIDATE.invokeExact(wx, wy);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    /** [0] hits, [1] misses, [2] prefetched, [3] bytes, [4] entries, [5] saved. */
    public static long[] chunkCacheStats() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(ValueLayout.JAVA_LONG, 6);
            int rc = (int) CHUNK_CACHE_STATS.invokeExact(out);
            if (rc != 0) {
                throw new IllegalStateException("chunk stats failed: " + rc);
            }

            long[] result = new long[6];
            for (int i = 0; i < 6; i++) {
                result[i] = out.getAtIndex(ValueLayout.JAVA_LONG, i);
            }
            return result;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    /** Parse a map-zone lua file into compact binary buffer (PMZ1). Null on failure. */
    public static byte[] mapZonesParse(String path) {
        MethodHandle mh = MAPZONES_PARSE;
        if (mh == null) return null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cPath = arena.allocateFrom(path);
            int needed = (int) mh.invokeExact(cPath, MemorySegment.NULL, 0);
            if (needed < 0) return null;
            MemorySegment out = arena.allocate(needed);
            int n = (int) mh.invokeExact(cPath, out, needed);
            if (n < 0) return null;
            return out.reinterpret(n).toArray(ValueLayout.JAVA_BYTE);
        } catch (Throwable t) {
            return null;
        }
    }
}
