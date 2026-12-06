package io.pzcore.agent;

import io.pzcore.patch.PzCorePatches;
import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchRegistry;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** Routes classes to the class patches declared by {@link PzCorePatches}. */
public final class GamePatchTransformer implements ClassFileTransformer {
    private final PatchRegistry registry = PatchApp.create()
        .addPlugins(PzCorePatches.plugins())
        .build();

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
}
