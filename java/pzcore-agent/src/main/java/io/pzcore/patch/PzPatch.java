package io.pzcore.patch;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares a class-file patch next to the method that implements it.
 *
 * The registry scans the agent classes for this annotation at startup, so the
 * class list is never duplicated in a separate table. Targets accept either
 * JVM form (zombie/iso/IsoChunk) or source form (zombie.iso.IsoChunk).
 *
 * Users can still disable or remap an entry at runtime in
 * Zomboid/PzCore/patch.properties; the annotation is the default.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface PzPatch {
    /** Stable id used by the runtime override file. */
    String id();

    /** Game classes this method patches. */
    String[] targets();

    /** Retransform the class if it is already loaded at agent start. */
    boolean early() default false;

    /** Free text for diagnostics and documentation. */
    String description() default "";
}
