package io.pzcore.patch.game.zombie.gameStates;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import io.pzcore.patch.api.PatchTarget;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.util.List;

/** Target: {@code zombie/gameStates/TISLogoState}. */
@PatchTarget(target = "zombie/gameStates/TISLogoState")
public final class TISLogoStatePatch extends ClassPatch {
    public TISLogoStatePatch() {
        super(List.of(new StartupIdleStep()));
    }

    /** Idle prefetch and cache warm-up while the logo is on screen. */
    private static final class StartupIdleStep implements PatchStep {
        @Override
        public String id() { return "startupIdle"; }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel enter = ClassfileSupport.method(model, "enter", "()V");
            if (enter == null) return null;

            boolean hasPrefetch = ClassfileSupport.hasCall(enter, "io/pzcore/agent/PzCoreAgent", "startLoadPrefetch");
            boolean hasPreload = ClassfileSupport.hasCall(enter, "io/pzcore/meta/PzCoreMetaCache", "preloadAsync");
            boolean hasWarm = ClassfileSupport.hasCall(enter, "io/pzcore/warm/PzCoreAnimationWarm", "warmAsync");
            boolean hasTilePreread = ClassfileSupport.hasCall(enter, "io/pzcore/cache/PzCoreTileCache", "prereadAsync");
            boolean hasClassWarm = ClassfileSupport.hasCall(enter, "io/pzcore/warm/PzCoreClassWarm", "warmAsync");
            if (hasPrefetch && hasPreload && hasWarm && hasTilePreread && hasClassWarm) return null;

            MethodTransform transform = MethodTransform.transformingCode(
                ClassfileSupport.prepend(builder -> {
                    if (!hasClassWarm) ClassfileSupport.staticCall(builder, "io/pzcore/warm/PzCoreClassWarm", "warmAsync", "()V");
                    if (!hasTilePreread) ClassfileSupport.staticCall(builder, "io/pzcore/cache/PzCoreTileCache", "prereadAsync", "()V");
                    if (!hasWarm) ClassfileSupport.staticCall(builder, "io/pzcore/warm/PzCoreAnimationWarm", "warmAsync", "()V");
                    if (!hasPreload) ClassfileSupport.staticCall(builder, "io/pzcore/meta/PzCoreMetaCache", "preloadAsync", "()V");
                    if (!hasPrefetch) ClassfileSupport.staticCall(builder, "io/pzcore/agent/PzCoreAgent", "startLoadPrefetch", "()V");
                })
            );
            return ClassfileSupport.routes(List.of(ClassfileSupport.Route.of("enter", "()V", transform)));
        }
    }
}
