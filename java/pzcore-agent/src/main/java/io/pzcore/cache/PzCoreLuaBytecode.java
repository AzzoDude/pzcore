package io.pzcore.cache;


import io.pzcore.agent.PzCoreLog;
import io.pzcore.cache.CacheStore;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Persistent cache for Kahlua compiled chunks.
 *
 * The game recompiles every base and mod .lua file from source on each cold
 * start. The compiler result is fully determined by the source text, the chunk
 * name, the per-file {@code rewriteEvents} flag and the compiler version, so a
 * compiled prototype is serialized here and read back with the stock
 * {@code Prototype.loadByteCode}.
 *
 * The stock {@code Prototype.dump} cannot be used: it writes a null prototype
 * name as a 2-byte short while the reader expects a 4-byte int, so any chunk
 * with anonymous nested functions desynchronizes the stream and fails to load.
 * This writer emits the same format with a 4-byte null, which the stock reader
 * accepts (it substitutes the parent name).
 *
 * The hook replaces the {@code LuaCompiler.loadis(Reader, ...)} call inside
 * {@code LuaManager.RunLuaInternal}. It never changes what is executed: a cache
 * hit returns the same chunk graph, a miss compiles through the stock
 * {@code loadis}, and any cache error falls back to that same stock call.
 *
 * Cache files live in Zomboid/PzCore/cache/lua and are keyed by a hash of the
 * source and chunk name, so an edited mod file is a miss, not stale bytecode.
 * Disable with -Dpzcore.luacache=off.
 */
public final class PzCoreLuaBytecode {
    private static final int MAGIC = 0x505A4C55; // "PZLU"
    private static final int FORMAT = 2;
    private static final int MAX_PROTO_DEPTH = 256;
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;
    private static final long MAX_FILES = Long.getLong("pzcore.luacache.max", 15_000L);

    private static final boolean ENABLED = !"off".equals(
        System.getProperty("pzcore.luacache")
    );

    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong MISSES = new AtomicLong();
    private static final AtomicLong WRITES = new AtomicLong();
    private static final AtomicLong CHARS_SAVED = new AtomicLong();
    private static final AtomicLong LOOKUPS = new AtomicLong();
    private static final AtomicBoolean PRUNED = new AtomicBoolean();
    private static final Object WRITE_LOCK = new Object();
    private static final int QUEUE_DEPTH = 1024;
    private static final BlockingQueue<Pending> PENDING =
        new ArrayBlockingQueue<>(QUEUE_DEPTH);
    private static final AtomicBoolean DROPPED = new AtomicBoolean();

    static {
        Thread writer = new Thread(
            PzCoreLuaBytecode::writerLoop, "pzcore-lua-cache"
        );
        writer.setDaemon(true);
        writer.setPriority(Thread.MIN_PRIORITY);
        writer.start();
    }

    private record Pending(Path file, long key, Object prototype) {}

    private static volatile Path dir;
    private static volatile Method loadReader;
    private static volatile boolean originSupported;
    private static volatile Method loadByteCode;
    private static volatile Field closurePrototype;
    private static volatile Field protoOrigin;
    private static volatile Field protoPrototypes;
    private static volatile Field protoName;
    private static volatile Field protoNumUpvalues;
    private static volatile Field protoNumParams;
    private static volatile Field protoIsVararg;
    private static volatile Field protoMaxStacksize;
    private static volatile Field protoCode;
    private static volatile Field protoConstants;
    private static volatile Field protoLines;
    private static volatile Field rewriteEvents;

    private PzCoreLuaBytecode() {}

    /**
     * Drop-in replacement for
     * {@code LuaCompiler.loadis(Reader, String, KahluaTable[, ChunkOrigin])}.
     * The four argument form is used on 42.23+, the three argument form on
     * 42.22.x; callers pass {@code null} for the missing origin.
     *
     * Declared with Object parameters so the agent does not need the game jar at
     * compile time; the transformer inserts a CHECKCAST back to LuaClosure.
     */
    public static Object compileOrLoad(
        Reader reader,
        String chunkName,
        Object env,
        Object origin
    ) throws IOException {
        if (!ENABLED) {
            return stockLoad(reader, chunkName, env, origin);
        }

        String source;
        try {
            source = readAll(reader);
        } catch (Throwable t) {
            // A reader that cannot be buffered is still compilable by the stock
            // path if it was simply closed early.
            throw t instanceof IOException io ? io : new IOException(t);
        }

        long key = hash(source, chunkName, rewriteEvents());
        Path file = dir().resolve(Long.toHexString(key) + ".luac");

        Object cached = tryLoad(file, key, env, origin);
        if (cached != null) {
            HITS.incrementAndGet();
            CHARS_SAVED.addAndGet(source.length());
            maybeLog();
            return cached;
        }

        Object closure = stockLoad(new StringReader(source), chunkName, env, origin);
        MISSES.incrementAndGet();
        store(file, key, closure);
        maybeLog();
        return closure;
    }

    private static Object stockLoad(
        Reader reader,
        String chunkName,
        Object env,
        Object origin
    ) throws IOException {
        try {
            initReflection();
            if (originSupported) {
                return loadReader.invoke(null, reader, chunkName, env, origin);
            }
            // 42.22.x and older compile without a ChunkOrigin parameter.
            return loadReader.invoke(null, reader, chunkName, env);
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IOException("PzCore Lua compile failed", cause);
        }
    }

    private static Object tryLoad(
        Path file,
        long key,
        Object env,
        Object origin
    ) {
        if (!Files.isRegularFile(file)) {
            return null;
        }

        try (DataInputStream in = new DataInputStream(
            new BufferedInputStream(Files.newInputStream(file), 64 * 1024)
        )) {
            if (in.readInt() != MAGIC || in.readInt() != FORMAT
                || in.readLong() != key) {
                deleteQuietly(file);
                return null;
            }

            initReflection();
            Object closure = loadByteCode.invoke(null, in, env);
            applyOrigin(closure, origin);
            return closure;
        } catch (Throwable t) {
            // Corrupt, truncated or incompatible cache: rebuild from source.
            deleteQuietly(file);
            return null;
        }
    }

    /**
     * Serialization and disk writes are moved off the load thread. The chunk
     * prototype is immutable, so it can be dumped later without racing the
     * executing world.
     */
    private static void store(Path file, long key, Object closure) {
        try {
            initReflection();
            Object prototype = closurePrototype.get(closure);
            if (!PENDING.offer(new Pending(file, key, prototype))
                && DROPPED.compareAndSet(false, true)) {
                PzCoreLog.warn("lua cache queue full; dropping writes");
            }
        } catch (Throwable t) {
            // A cache write must never fail a load.
        }
    }

    private static void writerLoop() {
        while (true) {
            Pending pending;
            try {
                pending = PENDING.take();
            } catch (InterruptedException e) {
                return;
            }

            try {
                writeEntry(pending);
                WRITES.incrementAndGet();
            } catch (Throwable ignored) {
                // Rebuilt next run.
            }
        }
    }

    private static void writeEntry(Pending pending) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(16 * 1024);
        DataOutputStream out = new DataOutputStream(buffer);
        out.writeInt(MAGIC);
        out.writeInt(FORMAT);
        out.writeLong(pending.key());
        dumpTo(pending.prototype(), out);
        out.flush();

        Path file = pending.file();
        Path root = dir();
        Files.createDirectories(root);
        String name = file.getFileName().toString();
        Path tmp = root.resolve(
            name + "." + Thread.currentThread().threadId() + ".tmp"
        );
        try (BufferedOutputStream stream = new BufferedOutputStream(
            Files.newOutputStream(tmp), 64 * 1024
        )) {
            buffer.writeTo(stream);
        }

        synchronized (WRITE_LOCK) {
            try {
                Files.move(
                    tmp, file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                );
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(
                    tmp, file, StandardCopyOption.REPLACE_EXISTING
                );
            }
        }
    }

    /**
     * Writes the stock Kahlua bytecode container plus the prototype tree.
     * Mirrors {@code Prototype.dumpPrototype} except null names use the reader's
     * 4-byte length encoding.
     */
    private static void dumpTo(Object prototype, DataOutputStream out)
        throws Exception {
        writeLuaHeader(out);
        dumpPrototype(prototype, out, 0);
    }

    private static void writeLuaHeader(DataOutputStream out) throws IOException {
        out.write(0x1B); // ESC
        out.write('L');
        out.write('u');
        out.write('a');
        out.write('Q');
        out.write(0); // format
        out.write(0); // little endian: no
        out.write(4); // int size
        out.write(4); // size_t size
        out.write(4); // instruction size
        out.write(8); // number size
        out.write(0); // integral
    }

    private static void dumpPrototype(Object prototype, DataOutputStream out, int depth)
        throws Exception {
        if (depth > MAX_PROTO_DEPTH) {
            throw new IOException("lua prototype nesting too deep");
        }

        writeString((String) protoName.get(prototype), out);
        out.writeInt(0); // line defined
        out.writeInt(0); // last line defined
        out.write(((Number) protoNumUpvalues.get(prototype)).intValue());
        out.write(((Number) protoNumParams.get(prototype)).intValue());
        out.write(protoIsVararg.getBoolean(prototype) ? 2 : 0);
        out.write(((Number) protoMaxStacksize.get(prototype)).intValue());

        int[] code = (int[]) protoCode.get(prototype);
        out.writeInt(code.length);
        for (int instruction : code) {
            out.writeInt(instruction);
        }

        Object[] constants = (Object[]) protoConstants.get(prototype);
        out.writeInt(constants.length);
        for (Object constant : constants) {
            if (constant == null) {
                out.write(0);
            } else if (constant instanceof Boolean value) {
                out.write(1);
                out.write(value ? 1 : 0);
            } else if (constant instanceof Double value) {
                out.write(3);
                out.writeLong(Double.doubleToLongBits(value));
            } else if (constant instanceof String value) {
                out.write(4);
                writeString(value, out);
            } else {
                throw new IOException(
                    "bad lua constant type: " + constant.getClass().getName()
                );
            }
        }

        Object[] children = (Object[]) protoPrototypes.get(prototype);
        out.writeInt(children.length);
        for (Object child : children) {
            dumpPrototype(child, out, depth + 1);
        }

        int[] lines = (int[]) protoLines.get(prototype);
        out.writeInt(lines.length);
        for (int line : lines) {
            out.writeInt(line);
        }

        out.writeInt(0); // upvalue names
        out.writeInt(0); // local variable names
    }

    /**
     * Same encoding as {@code Prototype.dumpString} for real strings, but a
     * null is written as the 4-byte zero the reader actually consumes.
     */
    private static void writeString(String value, DataOutputStream out)
        throws IOException {
        if (value == null) {
            out.writeInt(0);
            return;
        }

        ByteArrayOutputStream buffer = new ByteArrayOutputStream(
            value.length() + 2
        );
        DataOutputStream utf = new DataOutputStream(buffer);
        utf.writeUTF(value);
        utf.flush();

        byte[] bytes = buffer.toByteArray();
        int length = bytes.length - 2;
        out.writeInt(length + 1);
        out.write(bytes, 2, length);
        out.write(0);
    }

    /**
     * A bytecode round trip drops the ChunkOrigin that the compiler attached to
     * each prototype. Restore it so stack traces and mod attribution still point
     * at the defining file.
     */
    private static void applyOrigin(Object closure, Object origin) {
        if (closure == null || origin == null || protoOrigin == null) {
            return;
        }

        try {
            Object prototype = closurePrototype.get(closure);
            applyOrigin(prototype, origin, 0);
        } catch (Throwable ignored) {
            // Attribution only; the chunk still runs.
        }
    }

    private static void applyOrigin(Object prototype, Object origin, int depth)
        throws IllegalAccessException {
        if (prototype == null || depth > 64) {
            return;
        }

        protoOrigin.set(prototype, origin);
        Object[] children = (Object[]) protoPrototypes.get(prototype);
        if (children != null) {
            for (Object child : children) {
                applyOrigin(child, origin, depth + 1);
            }
        }
    }

    private static synchronized void initReflection() throws Exception {
        if (loadReader != null) {
            return;
        }

        ClassLoader loader = PzCoreLuaBytecode.class.getClassLoader();
        Class<?> compiler = Class.forName(
            "se.krka.kahlua.luaj.compiler.LuaCompiler", false, loader
        );
        Class<?> prototype = Class.forName(
            "se.krka.kahlua.vm.Prototype", false, loader
        );
        Class<?> closure = Class.forName(
            "se.krka.kahlua.vm.LuaClosure", false, loader
        );
        Class<?> table = Class.forName(
            "se.krka.kahlua.vm.KahluaTable", false, loader
        );

        // PZ 42.23+ added ChunkOrigin to LuaCompiler.loadis. Older builds
        // (e.g. the 42.22.x dedicated server) only expose the three argument
        // overload. Detect whichever the running game has.
        Method readerMethod;
        Field originField = null;
        boolean withOrigin = false;
        try {
            Class<?> chunkOrigin = Class.forName(
                "se.krka.kahlua.vm.ChunkOrigin", false, loader
            );
            readerMethod = compiler.getMethod(
                "loadis", Reader.class, String.class, table, chunkOrigin
            );
            withOrigin = true;
            try {
                originField = prototype.getField("origin");
            } catch (NoSuchFieldException ignored) {
                // Compiler still takes an origin but Prototype does not store
                // it; attribution is simply not restored.
            }
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            readerMethod = compiler.getMethod(
                "loadis", Reader.class, String.class, table
            );
        }

        loadReader = readerMethod;
        originSupported = withOrigin;
        protoOrigin = originField;
        loadByteCode = prototype.getMethod(
            "loadByteCode", java.io.InputStream.class, table
        );

        closurePrototype = closure.getField("prototype");
        protoPrototypes = prototype.getField("prototypes");
        protoName = prototype.getField("name");
        protoNumUpvalues = prototype.getField("numUpvalues");
        protoNumParams = prototype.getField("numParams");
        protoIsVararg = prototype.getField("isVararg");
        protoMaxStacksize = prototype.getField("maxStacksize");
        protoCode = prototype.getField("code");
        protoConstants = prototype.getField("constants");
        protoLines = prototype.getField("lines");
        rewriteEvents = compiler.getField("rewriteEvents");
    }

    private static boolean rewriteEvents() {
        try {
            initReflection();
            return rewriteEvents.getBoolean(null);
        } catch (Throwable t) {
            return false;
        }
    }

    private static Path dir() {
        Path current = dir;
        if (current == null) {
            current = CacheStore.cache().resolve("lua");
            dir = current;
            pruneIfNeeded(current);
        }
        return current;
    }

    /** Drops the oldest entries once the cache grows past its cap. */
    private static void pruneIfNeeded(Path root) {
        if (!PRUNED.compareAndSet(false, true) || MAX_FILES <= 0) {
            return;
        }

        try {
            if (!Files.isDirectory(root)) {
                return;
            }

            List<Path> files = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(root, "*.luac")) {
                for (Path path : stream) {
                    files.add(path);
                    if (files.size() > MAX_FILES * 2) {
                        break;
                    }
                }
            }

            if (files.size() <= MAX_FILES) {
                return;
            }

            files.sort(Comparator.comparingLong(PzCoreLuaBytecode::modified));
            long keep = MAX_FILES * 3 / 4;
            int remove = (int) Math.min(files.size(), files.size() - keep);
            for (int i = 0; i < remove; i++) {
                deleteQuietly(files.get(i));
            }
            PzCoreLog.info("lua cache pruned=" + remove + " kept=" + keep);
        } catch (Throwable t) {
            // Pruning is best effort.
        }
    }

    private static long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Rebuilt next run.
        }
    }

    private static String readAll(Reader reader) throws IOException {
        StringBuilder out = new StringBuilder(8 * 1024);
        char[] buffer = new char[8 * 1024];
        int read;
        while ((read = reader.read(buffer)) >= 0) {
            out.append(buffer, 0, read);
        }
        return out.toString();
    }

    private static long hash(String source, String chunkName, boolean rewrite) {
        long hash = FNV_OFFSET;
        hash = mix(hash, 0x9E3779B1);
        if (chunkName != null) {
            for (int i = 0; i < chunkName.length(); i++) {
                hash ^= chunkName.charAt(i);
                hash *= FNV_PRIME;
            }
        }
        hash = mix(hash, rewrite ? 0xC0FFEE : 0xBEEF);
        for (int i = 0; i < source.length(); i++) {
            hash ^= source.charAt(i);
            hash *= FNV_PRIME;
        }
        return mix(hash, FORMAT);
    }

    private static long mix(long hash, int value) {
        for (int shift = 0; shift < 32; shift += 8) {
            hash ^= (value >>> shift) & 0xFFL;
            hash *= FNV_PRIME;
        }
        return hash;
    }

    private static void maybeLog() {
        long count = LOOKUPS.incrementAndGet();
        if (count == 1 || count % 2000 == 0) {
            logStats();
        }
    }

    public static void logStats() {
        PzCoreLog.info(
            "lua cache lookups=" + LOOKUPS.get()
                + " hits=" + HITS.get()
                + " misses=" + MISSES.get()
                + " wrote=" + WRITES.get()
                + " srcCharsSaved=" + CHARS_SAVED.get()
        );
    }
}
