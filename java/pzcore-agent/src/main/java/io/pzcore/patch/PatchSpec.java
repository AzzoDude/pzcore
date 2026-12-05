package io.pzcore.patch;

/** One resolved patch target: one annotated method bound to one class. */
public record PatchSpec(
    String id,
    String className,
    boolean early,
    String description,
    PatchFn fn
) {}
