package io.pzcore.patch.api;

import io.pzcore.agent.PzCoreLog;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.util.List;
import java.util.stream.Collectors;

/**
 * All transformations for exactly one game class.
 *
 * <p>The file name mirrors the decompiled class (for example
 * {@code IsoWorldPatch} and {@code GameLoadingStateInner1Patch}). Multiple
 * feature steps live here but are composed into a single parse/write pass.
 */
public class ClassPatch {
    private final String target;
    private final boolean early;
    private final List<PatchStep> steps;

    protected ClassPatch(String target, boolean early, List<PatchStep> steps) {
        this.target = target;
        this.early = early;
        this.steps = List.copyOf(steps);
    }

    /** Metadata-driven constructor (use with @PatchTarget). */
    protected ClassPatch(List<PatchStep> steps) {
        PatchTarget meta = getClass().getAnnotation(PatchTarget.class);
        if (meta == null) throw new IllegalStateException("Missing @PatchTarget on " + getClass().getName());
        this.target = meta.target();
        this.early = meta.early();
        this.steps = List.copyOf(steps);
    }

    public String target() {
        return target;
    }

    public boolean early() {
        return early;
    }

    public List<PatchStep> steps() {
        return steps;
    }

    /**
     * Other class patches this one depends on (Bevy's {@code #[require]}).
     * {@link PatchApp} inserts missing requirements automatically.
     */
    public List<Class<? extends ClassPatch>> requires() {
        return List.of();
    }

    /** Same target and metadata with a subset of the steps. */
    public ClassPatch retainSteps(List<PatchStep> keep) {
        return new ClassPatch(target, early, keep);
    }

    public String ids() {
        return steps.stream().map(PatchStep::id).collect(Collectors.joining(","));
    }

    /** Returns patched bytes, or null when no step applies. */
    public byte[] apply(PatchContext context, byte[] bytes) {
        // Apply steps one pass at a time. Composing two transformingMethods()
        // transforms with andThen() intersects their method filters in the JDK
        // implementation, which silently drops steps that target other
        // methods. Separate passes are cheap here and always correct.
        byte[] current = bytes;
        int applied = 0;
        for (PatchStep step : steps) {
            try {
                ClassModel model = context.classFile().parse(current);
                step.onAdd(model);
                ClassTransform transform = step.transform(context, model);
                if (transform == null) {
                    continue;
                }
                current = context.classFile().transformClass(model, transform);
                applied++;
            } catch (Throwable t) {
                // Bevy isolates one bad component hook per entity; here one
                // bad step must not discard the other steps of the class.
                PzCoreLog.warn(
                    "patch " + target + " step " + step.id() + " skipped: " + t
                );
            }
        }
        if (applied == 0) {
            return null;
        }
        PzCoreLog.info(
            "patched " + target + " [" + applied + "/" + steps.size() + "]"
        );
        return current;
    }
}
