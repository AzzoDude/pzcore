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
import java.util.ArrayList;
import java.util.List;

/**
 * Avoids re-reading every Lua/script file just to recompute an unchanged
 * network checksum.
 *
 * <p>On a warm boot the script set is usually identical. The stock path reads
 * each file twice (once to load/compile, once for checksum) and strips CR
 * bytes while hashing. When the ordered file fingerprint matches the previous
 * run we can return the cached digest and skip the checksum reads entirely.
 *
 * <p>Safety: on any mismatch or error we replay the real addFile calls and let
 * the stock checksummer produce the digest.
 */
public final class PzCoreScriptChecksum {
    private static final boolean ENABLED = !"false".equalsIgnoreCase(
        System.getProperty("pzcore.checksum.cache", "true")
    );
    private static final int MAGIC = 0x505A5343; // PZSC
    private static final int VERSION = 1;

    private static final class Entry {
        final String rel;
        final String abs;
        final long size;
        final long mtime;

        Entry(String rel, String abs, long size, long mtime) {
            this.rel = rel;
            this.abs = abs;
            this.size = size;
            this.mtime = mtime;
        }
    }

    private static final class Cache {
        final String digest;
        final List<Entry> entries;

        Cache(String digest, List<Entry> entries) {
            this.digest = digest;
            this.entries = entries;
        }
    }

    private static final class State {
        final String channel;
        final Cache cache;
        final List<Entry> entries = new ArrayList<>(512);
        boolean deferred;
        boolean diverged;
        String resolvedDigest;

        State(String channel, Cache cache) {
            this.channel = channel;
            this.cache = cache;
            this.deferred = cache != null;
        }
    }

    private static final ThreadLocal<State> STATE = new ThreadLocal<>();

    private PzCoreScriptChecksum() {}

    public static void begin(String channel) {
        if (!ENABLED) {
            STATE.remove();
            return;
        }
        Cache cache = readCache(channel);
        STATE.set(new State(channel, cache));
    }

    /**
     * Replacement for {@code NetChecksum$Checksummer.addFile(rel, abs)}.
     */
    public static void addFile(Object checksummer, String rel, String abs) {
        State state = STATE.get();
        if (state == null) {
            realAdd(checksummer, rel, abs);
            return;
        }

        Entry entry = stat(rel, abs);
        state.entries.add(entry);

        if (!state.deferred || state.diverged) {
            realAdd(checksummer, rel, abs);
            return;
        }

        int i = state.entries.size() - 1;
        Cache cache = state.cache;
        if (cache == null || i >= cache.entries.size() || !same(entry, cache.entries.get(i))) {
            // Diverged: replay previous deferred entries into the real checksummer.
            replay(state, checksummer);
        }
        // else still a prefix match; keep deferring.
    }

    /**
     * Replacement for {@code NetChecksum$Checksummer.checksumToString()}.
     */
    public static String checksumToString(Object checksummer) {
        State state = STATE.get();
        if (state == null) {
            return realToString(checksummer);
        }
        try {
            if (state.resolvedDigest != null) {
                return state.resolvedDigest;
            }

            Cache cache = state.cache;
            if (state.deferred && !state.diverged && cache != null
                    && cache.entries.size() == state.entries.size()) {
                PzCoreLog.info("checksum cache hit channel=" + state.channel
                    + " files=" + state.entries.size());
                state.resolvedDigest = cache.digest;
                // GroupOfFiles was never populated in deferred mode; that only
                // affects detailed mismatch reports. Normal matching boots are
                // the common case and the cache key is the exact file fingerprint.
                return cache.digest;
            }

            if (state.deferred && !state.diverged) {
                // Prefix matched but length differed.
                replay(state, checksummer);
            }

            String digest = realToString(checksummer);
            state.resolvedDigest = digest;
            if (!state.diverged && !state.entries.isEmpty()) {
                writeCache(state.channel, new Cache(digest, new ArrayList<>(state.entries)));
                PzCoreLog.info("checksum cache saved channel=" + state.channel
                    + " files=" + state.entries.size());
            } else {
                PzCoreLog.info("checksum cache miss channel=" + state.channel
                    + " files=" + state.entries.size());
            }
            return digest;
        } catch (Throwable t) {
            // Safety: never break boot because of cache.
            PzCoreLog.warn("checksum cache failed channel=" + state.channel + ": " + t);
            try {
                return realToString(checksummer);
            } catch (Throwable t2) {
                throw rethrow(t);
            }
        }
    }

    private static void replay(State state, Object checksummer) {
        if (state.diverged) {
            return;
        }
        state.diverged = true;
        // We deferred entries 0..n-1 (all previous) but not the current one yet
        // except we already decided it mismatched. The current entry was added
        // to state.entries; replay all entries that were deferred (0..size-1).
        // But we must not double-replay. The caller will also not call realAdd
        // for current entry after replay returns (we handle below). So replay
        // everything up to and including current.
        int end = state.entries.size();
        // We only need to replay entries that were NOT already sent to real
        // checksummer. All entries before divergence were deferred; the current
        // one is also deferred-so-far. So replay 0..end-1.
        try {
            // Reset checksummer state by re-initializing GroupOfFiles/checksummer?
            // We can't reset safely here because caller already did reset.
            // Real checksummer has no files added yet (we deferred them), so
            // replaying from 0 is correct.
            for (int i = 0; i < end; i++) {
                Entry e = state.entries.get(i);
                realAdd(checksummer, e.rel, e.abs);
            }
        } catch (Throwable t) {
            PzCoreLog.warn("checksum cache replay failed channel=" + state.channel + ": " + t);
        }
    }

    private static Entry stat(String rel, String abs) {
        try {
            Path path = Path.of(abs);
            return new Entry(rel, abs, Files.size(path), Files.getLastModifiedTime(path).toMillis());
        } catch (Throwable t) {
            return new Entry(rel, abs, -1L, -1L);
        }
    }

    private static boolean same(Entry a, Entry b) {
        return a.size == b.size && a.mtime == b.mtime
            && safeEq(a.rel, b.rel) && safeEq(a.abs, b.abs);
    }

    private static boolean safeEq(String a, String b) {
        return a == null ? b == null : a.equals(b);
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

    private static Cache readCache(String channel) {
        Path file = cacheFile(channel);
        if (!Files.isRegularFile(file)) return null;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) return null;
            String ch = in.readUTF();
            if (!channel.equals(ch)) return null;
            String digest = in.readUTF();
            int n = in.readInt();
            if (n < 0 || n > 200000) return null;
            List<Entry> entries = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                entries.add(new Entry(in.readUTF(), in.readUTF(), in.readLong(), in.readLong()));
            }
            return new Cache(digest, entries);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeCache(String channel, Cache cache) {
        Path file = cacheFile(channel);
        Path tmp = Path.of(file.toString() + ".tmp");
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeUTF(channel);
                out.writeUTF(cache.digest);
                out.writeInt(cache.entries.size());
                for (Entry e : cache.entries) {
                    out.writeUTF(e.rel == null ? "" : e.rel);
                    out.writeUTF(e.abs == null ? "" : e.abs);
                    out.writeLong(e.size);
                    out.writeLong(e.mtime);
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
}
