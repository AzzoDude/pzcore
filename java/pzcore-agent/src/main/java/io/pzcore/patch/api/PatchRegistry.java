package io.pzcore.patch.api;

import java.lang.classfile.ClassFile;
import java.util.Map;
import java.util.Set;

/**
 * Immutable class-name to patch map. One lookup per transformed class, one
 * parse/write per class. There is no jar scan and no runtime override file.
 */
public final class PatchRegistry {
    private final Map<String, ClassPatch> byClass;
    private final Set<String> early;
    private final ClassFile classFile;

    PatchRegistry(
        Map<String, ClassPatch> byClass, Set<String> early, ClassFile classFile
    ) {
        this.byClass = Map.copyOf(byClass);
        this.early = Set.copyOf(early);
        this.classFile = classFile;
    }

    public byte[] patch(String className, byte[] bytes, boolean redefined) {
        ClassPatch patch = byClass.get(className);
        if (patch == null) {
            return null;
        }
        return patch.apply(new PatchContext(classFile, redefined), bytes);
    }

    public boolean isEarlyClass(String className) {
        return early.contains(className);
    }

    public Set<String> targets() {
        return byClass.keySet();
    }
}
