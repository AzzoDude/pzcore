package io.pzcore.patch.api;

import java.lang.classfile.ClassFile;

/**
 * Per-transform context. Kept small so the transformer can stay allocation
 * free apart from the parsed class model.
 */
public record PatchContext(ClassFile classFile, boolean redefined) {}
