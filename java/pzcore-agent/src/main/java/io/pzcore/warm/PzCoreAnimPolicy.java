package io.pzcore.warm;

import io.pzcore.agent.PzCoreLog;
import io.pzcore.agent.PzCoreModState;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Server-only policy for skinned animation clips.
 *
 * <p>A dedicated server never renders a skinned mesh, so it never samples
 * animation clips. The only clips the boot actually needs are the three the
 * base body models declare as dependencies ({@code bob/bob_idle},
 * {@code bob/bob_walk}, {@code bob/bob_run}); {@code ModelManager.create()}
 * throws if they are missing. Everything else is pure render data.
 *
 * <p>This helper is spliced into {@code ModelManager.loadAnimsFromDir} in place
 * of the {@code loadAnim} call. On a server it registers and queues only the
 * required clips and returns {@code null} for the rest, so the ~500 MB of base
 * game clip import disappears from the load barrier while the mesh walk and
 * every mod clip stay untouched. Set {@code -Dpzcore.anim.clips.server=true}
 * to restore vanilla behaviour.
 */
public final class PzCoreAnimPolicy {
    private static final String MODEL_MANAGER =
        "zombie.core.skinnedmodel.ModelManager";
    private static final String[] REQUIRED = {
        "bob/bob_idle", "bob/bob_walk", "bob/bob_run"
    };

    private static volatile boolean announced;
    private static volatile Method loadAnim;
    private static volatile Field gameAnimations;
    private static volatile boolean lookupFailed;

    private PzCoreAnimPolicy() {}

    /**
     * Drop-in replacement for
     * {@code ModelManager.loadAnim(String, ModelMesh, ModAnimations)}.
     *
     * @return the real {@code AnimationAsset} for a kept clip, else {@code null}
     */
    public static Object loadAnim(
        Object manager, String name, Object mesh, Object modAnimations
    ) {
        if (skip(manager, name, modAnimations)) {
            return null;
        }
        try {
            Method method = loadAnim;
            if (method == null) {
                method = findLoadAnim();
                loadAnim = method;
            }
            return method.invoke(manager, name, mesh, modAnimations);
        } catch (Throwable t) {
            PzCoreLog.warn("animation load hook failed for " + name + ": " + t);
            return null;
        }
    }

    private static boolean skip(
        Object manager, String name, Object modAnimations
    ) {
        if (!PzCoreModState.isServerMode()
            || Boolean.getBoolean("pzcore.anim.clips.server")) {
            return false;
        }
        if (!isBaseGame(manager, modAnimations) || isRequired(name)) {
            return false;
        }
        if (!announced) {
            announced = true;
            PzCoreLog.info(
                "server: skipping base animation clip import (render-only data)"
            );
        }
        return true;
    }

    private static boolean isRequired(String name) {
        if (name == null) {
            return false;
        }
        for (String required : REQUIRED) {
            if (required.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True only for the base game's {@code ModAnimations} instance. Mod clips
     * live in their own instances and are always loaded.
     */
    private static boolean isBaseGame(Object manager, Object modAnimations) {
        if (lookupFailed) {
            return false;
        }
        try {
            Field field = gameAnimations;
            if (field == null) {
                field = Class.forName(MODEL_MANAGER)
                    .getDeclaredField("gameAnimations");
                field.setAccessible(true);
                gameAnimations = field;
            }
            return field.get(manager) == modAnimations;
        } catch (Throwable t) {
            lookupFailed = true;
            PzCoreLog.warn("animation policy disabled: " + t);
            return false;
        }
    }

    private static Method findLoadAnim() throws ReflectiveOperationException {
        for (Method method : Class.forName(MODEL_MANAGER).getDeclaredMethods()) {
            if ("loadAnim".equals(method.getName())
                && method.getParameterCount() == 3) {
                method.setAccessible(true);
                return method;
            }
        }
        throw new NoSuchMethodException("ModelManager.loadAnim");
    }
}
