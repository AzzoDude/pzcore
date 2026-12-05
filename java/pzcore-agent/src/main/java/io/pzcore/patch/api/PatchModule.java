package io.pzcore.patch.api;

import java.util.List;

/** A feature group that contributes one {@link ClassPatch} per game class. */
public interface PatchModule {
    List<ClassPatch> patches();
}
