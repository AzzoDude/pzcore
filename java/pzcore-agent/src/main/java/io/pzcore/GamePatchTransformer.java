package io.pzcore;

import io.pzcore.patch.PatchRegistry;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** Routes classes to the patches declared by {@code @PzPatch}. */
public final class GamePatchTransformer implements ClassFileTransformer {
    private final PatchRegistry registry = PatchRegistry.load();

    @Override
    public byte[] transform(
        ClassLoader loader,
        String className,
        Class<?> classBeingRedefined,
        ProtectionDomain protectionDomain,
        byte[] classfileBuffer
    ) {
        return registry.patch(
            className, classfileBuffer, classBeingRedefined != null
        );
    }

    public boolean isEarlyClass(String className) {
        return registry.isEarlyClass(className);
    }

    /** Class currently mapped to a manifest id, or null if disabled. */
    public String className(String id) {
        return registry.className(id);
    }
}
