package io.pzcore.patch.api;

import java.lang.classfile.ClassFile;

/**
 * Per-transform context. Kept small so the transformer can stay allocation
 * free apart from the parsed class model.
 */
public final class PatchContext {
    private final ClassFile classFile;
    private final boolean redefined;

    public PatchContext(ClassFile classFile, boolean redefined) {
        this.classFile = classFile;
        this.redefined = redefined;
    }

    public ClassFile classFile() {
        return classFile;
    }

    public boolean redefined() {
        return redefined;
    }
}
