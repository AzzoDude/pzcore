package io.pzcore.patch.game.zombie.core.skinnedmodel.advancedanimation;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.reflect.AccessFlag;
import java.util.List;

/** Target: {@code .../AnimationSet}. */
public final class AnimationSetPatch extends ClassPatch {
    private static final String TARGET =
        "zombie/core/skinnedmodel/advancedanimation/AnimationSet";
    private static final String DESC =
        "(Ljava/lang/String;Z)Lzombie/core/skinnedmodel/advancedanimation/AnimationSet;";

    public AnimationSetPatch() {
        super(TARGET, true, List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "animationSet";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "GetAnimationSet", DESC);
            if (method == null
                || method.flags().has(AccessFlag.SYNCHRONIZED)) {
                return null;
            }
            return ClassfileSupport.method(
                "GetAnimationSet", DESC, ClassfileSupport.synchronize()
            );
        }
    }
}
