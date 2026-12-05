package io.pzcore.patch;

/** A single class-file patch implementation. */
@FunctionalInterface
public interface PatchFn {
    byte[] patch(String className, byte[] classfileBuffer, boolean redefined);
}
