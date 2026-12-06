package io.pzcore.agent;

import io.pzcore.cache.CacheStore;
import io.pzcore.cache.PzCoreTileJit;
import io.pzcore.ffi.PzCoreFFI;
import io.pzcore.meta.PzCoreMetaCache;
import io.pzcore.patch.PzCorePatches;
import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchPlugin;
import io.pzcore.patch.api.PatchRegistry;
import io.pzcore.warm.PzCoreAnimationWarm;
import io.pzcore.warm.PzCoreClassWarm;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.List;

/**
 * Boot lifecycle plugins, the agent-side counterpart of Bevy's
 * {@code DefaultPlugins}.
 *
 * <p>{@link PzCoreAgent#premain} only composes the app; each plugin registers
 * one startup action. Ordering is declared with {@link PatchPlugin#after()}
 * and resolved by {@link PatchApp}.
 */
public final class PzCorePlugins {
    private PzCorePlugins() {}

    /** Bevy's {@code DefaultPlugins}: every patch and boot plugin in build order. */
    public static List<PatchPlugin> defaults() {
        List<PatchPlugin> all = new ArrayList<>(PzCorePatches.plugins());
        all.add(new CachePlugin());
        all.add(new NativePlugin());
        all.add(new PrefetchPlugin());
        all.add(new WarmPlugin());
        all.add(new ShutdownPlugin());
        all.add(new TransformerPlugin());
        all.add(new StatusPlugin());
        return List.copyOf(all);
    }

    /** Migrates legacy launcher state before anything reads the cache. */
    private static final class CachePlugin implements PatchPlugin {
        @Override
        public String id() {
            return "cache";
        }

        @Override
        public void build(PatchApp app) {
            app.onStartup(a -> CacheStore.migrateLegacy());
        }
    }

    /** Initialises the native library; halts the app when the ABI mismatches. */
    private static final class NativePlugin implements PatchPlugin {
        @Override
        public String id() {
            return "native";
        }

        @Override
        public void build(PatchApp app) {
            app.onStartup(a -> {
                try {
                    int abi = PzCoreFFI.abiVersion();
                    PzCoreLog.info("native ABI = " + abi);
                    if (abi != PzCoreFFI.ABI_VERSION) {
                        PzCoreLog.warn(
                            "native ABI mismatch: agent=" + PzCoreFFI.ABI_VERSION
                                + " native=" + abi + "; PzCore disabled"
                        );
                        a.halt();
                        return;
                    }
                    PzCoreLog.info(
                        "plugins = " + String.join(", ", PzCoreFFI.plugins())
                    );
                } catch (Throwable t) {
                    PzCoreLog.warn("native init failed, PzCore disabled: " + t);
                    a.halt();
                }
            });
        }
    }

    /** Starts the native prefetch so the boot window is not wasted. */
    private static final class PrefetchPlugin implements PatchPlugin {
        @Override
        public String id() {
            return "prefetch";
        }

        @Override
        public List<Class<? extends PatchPlugin>> after() {
            return List.of(NativePlugin.class);
        }

        @Override
        public void build(PatchApp app) {
            app.onStartup(a -> PzCoreAgent.startLoadPrefetch());
        }
    }

    /** Runs the client/server warmups. */
    private static final class WarmPlugin implements PatchPlugin {
        @Override
        public String id() {
            return "warm";
        }

        @Override
        public List<Class<? extends PatchPlugin>> after() {
            return List.of(NativePlugin.class);
        }

        @Override
        public void build(PatchApp app) {
            app.onStartup(a -> {
                if (PzCoreModState.isServerMode()) {
                    try { PzCoreMetaCache.preloadAsync(); } catch (Throwable ignored) {}
                    try { io.pzcore.cache.PzCoreTileCache.prereadAsync(); } catch (Throwable ignored) {}
                    // The player animation set is only parsed when a player
                    // joins; opt-in on server: -Dpzcore.anim.server=true
                    if (Boolean.getBoolean("pzcore.anim.server")) {
                        try { PzCoreAnimationWarm.warmAsync(); } catch (Throwable ignored) {}
                    }
                    try { PzCoreClassWarm.warmAsync(); } catch (Throwable ignored) {}
                    PzCoreLog.info("server warmups started");
                } else {
                    // Client: preload meta early so the first save load can
                    // reuse the prebuilt grid.
                    try { PzCoreMetaCache.preloadAsync(); } catch (Throwable ignored) {}
                }
            });
        }
    }

    /** Registers the shutdown summary hook. */
    private static final class ShutdownPlugin implements PatchPlugin {
        @Override
        public String id() {
            return "shutdown";
        }

        @Override
        public void build(PatchApp app) {
            app.onStartup(a -> Runtime.getRuntime().addShutdownHook(
                new Thread(PzCoreAgent::shutdownSummary, "pzcore-summary")
            ));
        }
    }

    /** Installs the class transformer and retransforms already-linked targets. */
    private static final class TransformerPlugin implements PatchPlugin {
        @Override
        public String id() {
            return "transformer";
        }

        @Override
        public List<Class<? extends PatchPlugin>> after() {
            return List.of(NativePlugin.class);
        }

        @Override
        public void build(PatchApp app) {
            app.onStartup(a -> {
                Instrumentation inst = a.resource(Instrumentation.class);
                PatchRegistry registry = a.resource(PatchRegistry.class);
                if (inst == null || registry == null) {
                    PzCoreLog.warn("transformer: missing instrumentation/registry");
                    return;
                }
                GamePatchTransformer patchTransformer =
                    new GamePatchTransformer(registry);
                inst.addTransformer(patchTransformer, true);

                // Some classes are already linked before premain in some
                // launches. Retransform the manifest's early entries so their
                // hooks are live.
                for (Class<?> type : inst.getAllLoadedClasses()) {
                    String name = type.getName();
                    if (!patchTransformer.isEarlyClass(name.replace('.', '/'))) {
                        continue;
                    }
                    try {
                        inst.retransformClasses(type);
                        PzCoreLog.info("retransformed early-loaded " + name);
                    } catch (Throwable t) {
                        PzCoreLog.warn(
                            "early retransform failed for " + name + ": " + t
                        );
                    }
                }
            });
        }
    }

    /** Publishes status and installs the tile JIT directives. */
    private static final class StatusPlugin implements PatchPlugin {
        @Override
        public String id() {
            return "status";
        }

        @Override
        public List<Class<? extends PatchPlugin>> after() {
            return List.of(NativePlugin.class, TransformerPlugin.class);
        }

        @Override
        public void build(PatchApp app) {
            app.onStartup(a -> {
                PzCoreStatus.start(PzCoreFFI.ABI_VERSION);
                PzCoreTileJit.install();
                PzCoreLog.info("chunk cache transformer armed");
            });
        }
    }
}
