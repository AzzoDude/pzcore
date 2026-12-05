package io.pzcore.patch.api;

import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;

/**
 * One independently switchable transformation for a target class.
 *
 * <p>Returning {@code null} means "this step does not apply to this class".
 * Returning a transform adds it to the class patch pipeline.
 */
public interface PatchStep {
    /** Stable id used in logs and diagnostics. */
    String id();

    /** Builds the transform, or returns null when the target shape is absent. */
    ClassTransform transform(PatchContext context, ClassModel model);
}
