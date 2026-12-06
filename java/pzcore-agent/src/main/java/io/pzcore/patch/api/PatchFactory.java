package io.pzcore.patch.api;

import io.pzcore.agent.PzCoreLog;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassHierarchyResolver.ClassHierarchyInfo;
import java.lang.constant.ClassDesc;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds the immutable class-patch registry from the explicit module list. */
public final class PatchFactory {
    private PatchFactory() {}

    public static PatchRegistry create(List<PatchModule> modules) {
        return create(modules, PatchFactory.class.getClassLoader());
    }

    public static PatchRegistry create(
        List<PatchModule> modules, ClassLoader loader
    ) {
        long start = System.nanoTime();
        Map<String, ClassPatch> byClass = new LinkedHashMap<>();
        Set<String> early = new LinkedHashSet<>();
        Set<String> ids = new LinkedHashSet<>();
        int active = 0;

        for (PatchModule module : modules) {
            for (ClassPatch patch : module.patches()) {
                ClassPatch previous = byClass.putIfAbsent(
                    patch.target(), patch
                );
                if (previous != null) {
                    throw new IllegalStateException(
                        "duplicate class patch for " + patch.target()
                    );
                }
                if (patch.early()) {
                    early.add(patch.target());
                }
                for (PatchStep step : patch.steps()) {
                    ids.add(step.id());
                    active++;
                }
            }
        }

        long ms = (System.nanoTime() - start) / 1_000_000L;
        PzCoreLog.info(
            "patches active=" + active
                + " classes=" + byClass.size()
                + " ids=" + ids.size()
                + " buildMs=" + ms
        );
        ClassFile classFile = ClassFile.of(
            ClassFile.ClassHierarchyResolverOption.of(hierarchy(loader))
        );
        return new PatchRegistry(byClass, early, classFile);
    }

    /**
     * The stack-map generator needs superclass/interface information for the
     * game classes it sees. The default JDK resolver only knows java.base.
     * Parse the game class files as resources, then fall back to the default
     * resolver, then to Object (the old ASM getCommonSuperClass fallback).
     */
    private static ClassHierarchyResolver hierarchy(ClassLoader loader) {
        ClassHierarchyResolver resources;
        try {
            resources = ClassHierarchyResolver.ofResourceParsing(loader).cached();
        } catch (Throwable ignored) {
            resources = null;
        }
        ClassHierarchyResolver resourceResolver = resources;
        ClassHierarchyResolver jdk = ClassHierarchyResolver.defaultResolver();
        ClassDesc object = ClassDesc.of("java.lang.Object");

        return desc -> {
            if (resourceResolver != null) {
                try {
                    ClassHierarchyInfo info = resourceResolver.getClassInfo(desc);
                    if (info != null) {
                        return info;
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                ClassHierarchyInfo info = jdk.getClassInfo(desc);
                if (info != null) {
                    return info;
                }
            } catch (Throwable ignored) {
            }
            return ClassHierarchyInfo.ofClass(object);
        };
    }
}
