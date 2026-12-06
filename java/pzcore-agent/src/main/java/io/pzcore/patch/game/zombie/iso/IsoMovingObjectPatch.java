package io.pzcore.patch.game.zombie.iso;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.util.List;

/** Target: {@code zombie/iso/IsoMovingObject}. */
@PatchTarget(target = "zombie/iso/IsoMovingObject", early = true)
public final class IsoMovingObjectPatch extends ClassPatch {
    private static final String DESC = "(Lzombie/iso/sprite/IsoSprite;Z)V";

    public IsoMovingObjectPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "movingObject";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "<init>", DESC);
            if (method == null
                || ClassfileSupport.hasCall(
                    method, "io/pzcore/hook/PzCoreLoadProfiler", "mark"
                )) {
                return null;
            }
            var code = ClassfileSupport.insertAfter(
                ClassfileSupport.putField("sprite"),
                builder -> ClassfileSupport.mark(builder, "playerSpriteCreate")
            ).andThen(ClassfileSupport.insertAfter(
                ClassfileSupport.putField("animationRecorder"),
                builder -> ClassfileSupport.mark(builder, "playerAnimRecorder")
            ));
            return ClassfileSupport.method(
                "<init>", DESC, MethodTransform.transformingCode(code)
            );
        }
    }
}

