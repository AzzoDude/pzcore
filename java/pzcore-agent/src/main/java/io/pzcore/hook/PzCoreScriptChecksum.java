package io.pzcore.hook;

import io.pzcore.agent.PzCoreLog;
import io.pzcore.cache.CacheStore;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Avoids re-reading every Lua/script file just to recompute an unchanged
 * network checksum.
 *
 * <p>DOD-ish hot path: fingerprint is stored as parallel primitive arrays (no
 * per-file objects) to keep GC pressure near zero on warm boots.
 */
public final class PzCoreScriptChecksum {
    private static final boolean ENABLED = !"false".equalsIgnoreCase(
        System.getProperty("pzcore.checksum.cache", "true")
    );
    private static final int MAGIC = 0x505A5343; // PZSC
    private static final int VERSION = 2;
    private static final int INITIAL = 1024;

    private static final class Fingerprint {
        final String digest;
        final int count;
        final long[] sizes;
        final long[] mtimes;
        final int[] pathHash;

        Fingerprint(String digest, int count, long[] sizes, long[] mtimes, int[] pathHash) {
            this.digest = digest;
            this.count = count;
            this.sizes = sizes;
            this.mtimes = mtimes;
            this.pathHash = pathHash;
        }
    }

    private static final class State {
        final String channel;
        final Fingerprint cache;
        // Parallel arrays (DOD): no Entry objects.
        String[] rels = new String[INITIAL];
        String[] abss = new String[INITIAL];
        long[] sizes = new long[INITIAL];
        long[] mtimes = new long[INITIAL];
        int[] pathHash = new int[INITIAL];
        int count;
        boolean deferred;
        boolean diverged;
        String resolvedDigest;

        State(String channel, Fingerprint cache) {
            this.channel = channel;
            this.cache = cache;
            this.deferred = cache != null;
        }

        void ensure(int need) {
            if (need <= rels.length) return;
            int n = rels.length * 2;
            while (n < need) n *= 2;
            rels = copyStr(rels, n);
            abss = copyStr(abss, n);
            sizes = copyLong(sizes, n);
            mtimes = copyLong(mtimes, n);
            pathHash = copyInt(pathHash, n);
        }
    }

    private static final ThreadLocal<State> STATE = new ThreadLocal<>();

    private PzCoreScriptChecksum() {}

    public static void begin(String channel) {
        if (!ENABLED) {
            STATE.remove();
            return;
        }
        STATE.set(new State(channel, readCache(channel)));
    }

    /** Replacement for {@code NetChecksum$Checksummer.addFile(rel, abs)}. */
    public static void addFile(Object checksummer, String rel, String abs) {
        State state = STATE.get();
        if (state == null) {
            realAdd(checksummer, rel, abs);
            return;
        }

        int i = state.count;
        state.ensure(i + 1);
        state.rels[i] = rel;
        state.abss[i] = abs;
        long size = -1L;
        long mtime = -1L;
        try {
            Path path = Path.of(abs);
            size = Files.size(path);
            mtime = Files.getLastModifiedTime(path).toMillis();
        } catch (Throwable ignored) {}
        state.sizes[i] = size;
        state.mtimes[i] = mtime;
        state.pathHash[i] = pathHash(rel, abs);
        state.count = i + 1;

        if (!state.deferred || state.diverged) {
            realAdd(checksummer, rel, abs);
            return;
        }

        Fingerprint cache = state.cache;
        if (cache == null || i >= cache.count
                || cache.sizes[i] != size
                || cache.mtimes[i] != mtime
                || cache.pathHash[i] != state.pathHash[i]) {
            replay(state, checksummer);
        }
        // else prefix matches; keep deferring (no file read/hash).
    }

    /** Replacement for {@code NetChecksum$Checksummer.checksumToString()}. */
    public static String checksumToString(Object checksummer) {
        State state = STATE.get();
        if (state == null) {
            return realToString(checksummer);
        }
        try {
            if (state.resolvedDigest != null) {
                return state.resolvedDigest;
            }

            Fingerprint cache = state.cache;
            if (state.deferred && !state.diverged && cache != null
                    && cache.count == state.count) {
                PzCoreLog.info("checksum cache hit channel=" + state.channel
                    + " files=" + state.count);
                state.resolvedDigest = cache.digest;
                return cache.digest;
            }

            if (state.deferred && !state.diverged) {
                replay(state, checksummer); // length mismatch
            }

            String digest = realToString(checksummer);
            state.resolvedDigest = digest;
            if (!state.diverged && state.count > 0) {
                writeCache(state);
                PzCoreLog.info("checksum cache saved channel=" + state.channel
                    + " files=" + state.count);
            } else {
                PzCoreLog.info("checksum cache miss channel=" + state.channel
                    + " files=" + state.count);
            }
            return digest;
        } catch (Throwable t) {
            PzCoreLog.warn("checksum cache failed channel=" + state.channel + ": " + t);
            try {
                return realToString(checksummer);
            } catch (Throwable t2) {
                throw rethrow(t);
            }
        }
    }

    private static void replay(State state, Object checksummer) {
        if (state.diverged) return;
        state.diverged = true;
        // Real checksummer was only reset; no files added yet. Replay all.
        for (int i = 0; i < state.count; i++) {
            try {
                realAdd(checksummer, state.rels[i], state.abss[i]);
            } catch (Throwable t) {
                PzCoreLog.warn("checksum cache replay failed channel=" + state.channel + ": " + t);
                break;
            }
        }
    }

    private static int pathHash(String rel, String abs) {
        int h = 1;
        h = 31 * h + (rel == null ? 0 : rel.hashCode());
        h = 31 * h + (abs == null ? 0 : abs.hashCode());
        return h;
    }

    private static void realAdd(Object checksummer, String rel, String abs) {
        try {
            checksummer.getClass().getMethod("addFile", String.class, String.class)
                .invoke(checksummer, rel, abs);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    private static String realToString(Object checksummer) {
        try {
            return (String) checksummer.getClass().getMethod("checksumToString")
                .invoke(checksummer);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t.getCause() != null) t = t.getCause();
        if (t instanceof RuntimeException re) return re;
        if (t instanceof Error e) throw e;
        return new RuntimeException(t);
    }

    private static Path cacheFile(String channel) {
        return CacheStore.file("checksum-" + channel + ".bin");
    }

    private static Fingerprint readCache(String channel) {
        Path file = cacheFile(channel);
        if (!Files.isRegularFile(file)) return null;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            int magic = in.readInt();
            int ver = in.readInt();
            if (magic != MAGIC || (ver != VERSION && ver != 1)) return null;
            String ch = in.readUTF();
            if (!channel.equals(ch)) return null;
            String digest = in.readUTF();
            int n = in.readInt();
            if (n < 0 || n > 200000) return null;
            long[] sizes = new long[n];
            long[] mtimes = new long[n];
            int[] hashes = new int[n];
            for (int i = 0; i < n; i++) {
                String rel = in.readUTF();
                String abs = in.readUTF();
                sizes[i] = in.readLong();
                mtimes[i] = in.readLong();
                hashes[i] = pathHash(rel, abs);
            }
            return new Fingerprint(digest, n, sizes, mtimes, hashes);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeCache(State state) {
        Path file = cacheFile(state.channel);
        Path tmp = Path.of(file.toString() + ".tmp");
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeUTF(state.channel);
                out.writeUTF(state.resolvedDigest);
                out.writeInt(state.count);
                for (int i = 0; i < state.count; i++) {
                    out.writeUTF(state.rels[i] == null ? "" : state.rels[i]);
                    out.writeUTF(state.abss[i] == null ? "" : state.abss[i]);
                    out.writeLong(state.sizes[i]);
                    out.writeLong(state.mtimes[i]);
                }
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ignored) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable t) {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
        }
    }

    private static String[] copyStr(String[] src, int n) {
        String[] dst = new String[n];
        System.arraycopy(src, 0, dst, 0, src.length);
        return dst;
    }

    private static long[] copyLong(long[] src, int n) {
        long[] dst = new long[n];
        System.arraycopy(src, 0, dst, 0, src.length);
        return dst;
    }

    private static int[] copyInt(int[] src, int n) {
        int[] dst = new int[n];
        System.arraycopy(src, 0, dst, 0, src.length);
        return dst;
    }
}
