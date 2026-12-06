package io.pzcore.cache;


import io.pzcore.agent.PzCoreLog;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Caches compiled model shaders.
 *
 * Model.CreateShader hops to the render thread and blocks for about a frame
 * even when the shader already exists. Animal definitions alone ask for the
 * same model shaders hundreds of times during a modded load. A cache hit needs
 * no GL context, so it can answer on the calling thread.
 */
public final class PzCoreShaderCache {
    private static final ConcurrentHashMap<String, Object> CACHE =
        new ConcurrentHashMap<>();
    private static final Field EFFECT;
    private static final Field IS_STATIC;

    private static volatile boolean broken;
    private static volatile boolean announced;
    private static long hits;
    private static long misses;

    static {
        Field effect = null;
        Field isStatic = null;
        try {
            Class<?> model = Class.forName(
                "zombie.core.skinnedmodel.model.Model"
            );
            effect = model.getField("effect");
            isStatic = model.getField("isStatic");
        } catch (Throwable t) {
            broken = true;
        }
        EFFECT = effect;
        IS_STATIC = isStatic;
    }

    private PzCoreShaderCache() {}

    /** Called at the start of Model.CreateShader. */
    public static boolean tryHit(Object model, String name) {
        if (broken || name == null) {
            return false;
        }
        try {
            boolean isStatic = IS_STATIC.getBoolean(model);
            Object shader = CACHE.get(key(name, isStatic));
            if (shader == null) {
                misses++;
                return false;
            }
            EFFECT.set(model, shader);
            hits++;
            announce();
            return true;
        } catch (Throwable t) {
            broken = true;
            PzCoreLog.warn("shader cache disabled: " + t);
            return false;
        }
    }

    /** Called after Model.CreateShader has created the shader. */
    public static void record(Object model, String name) {
        if (broken || name == null) {
            return;
        }
        try {
            Object shader = EFFECT.get(model);
            if (shader != null) {
                CACHE.put(key(name, IS_STATIC.getBoolean(model)), shader);
            }
        } catch (Throwable t) {
            broken = true;
            PzCoreLog.warn("shader cache record failed: " + t);
        }
    }

    private static String key(String name, boolean isStatic) {
        return name + (isStatic ? "|s" : "|d");
    }

    private static void announce() {
        if (!announced) {
            announced = true;
            PzCoreLog.info(
                "shader cache active (models=" + CACHE.size() + ")"
            );
        }
    }
}
