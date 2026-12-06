package io.pzcore.patch.game.zombie.core.skinnedmodel.advancedanimation;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.util.List;

/** Target: {@code .../AdvancedAnimator}. */
@PatchTarget(target = "zombie/core/skinnedmodel/advancedanimation/AdvancedAnimator", early = true)
public final class AdvancedAnimatorPatch extends ClassPatch {
    private static final String DESC =
        "(Lzombie/core/skinnedmodel/advancedanimation/IAnimatable;Ljava/lang/String;)V";

    public AdvancedAnimatorPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "advancedAnimator";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "init", DESC);
            if (method == null
                || ClassfileSupport.hasCall(
                    method, "io/pzcore/warm/PzCoreAnimationWarm", "awaitIfPlayer"
                )) {
                return null;
            }
            return ClassfileSupport.method(
                "init", DESC,
                MethodTransform.transformingCode(
                    ClassfileSupport.prepend(builder -> {
                        builder.aload(2);
                        ClassfileSupport.staticCall(
                            builder, "io/pzcore/warm/PzCoreAnimationWarm",
                            "awaitIfPlayer", "(Ljava/lang/String;)V"
                        );
                    })
                )
            );
        }
    }
}

