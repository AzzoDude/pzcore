package io.pzcore.patch.api;

import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.util.List;

/**
 * One independently switchable transformation for a target class.
 *
 * <p>Returning {@code null} means "this step does not apply to this class".
 * Returning a transform adds it to the class patch pipeline.
 *
 * <p>A step is the patch-level equivalent of a Bevy component, so it carries
 * the same lifecycle metadata: {@link #requires()} (sibling steps that must
 * exist) and {@link #onAdd(ClassModel)} (validation when it is first
 * attached).
 */
public interface PatchStep {
    /** Stable id used in logs and diagnostics. */
    String id();

    /** Ids of other steps in the same class patch that must be present. */
    default List<String> requires() {
        return List.of();
    }

    /**
     * Called once per transform, before {@link #transform}. Throw to signal a
     * missing anchor; the class patch logs it and skips only this step.
     */
    default void onAdd(ClassModel model) {}

    /** Builds the transform, or returns null when the target shape is absent. */
    ClassTransform transform(PatchContext context, ClassModel model);
}
