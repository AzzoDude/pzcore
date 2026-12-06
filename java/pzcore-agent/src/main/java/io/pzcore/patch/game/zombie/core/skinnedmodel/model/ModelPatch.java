package io.pzcore.patch.game.zombie.core.skinnedmodel.model;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.util.List;

/** Target: {@code zombie/core/skinnedmodel/model/Model}. */
@PatchTarget(target = "zombie/core/skinnedmodel/model/Model", early = true)
public final class ModelPatch extends ClassPatch {
    private static final String DESC = "(Ljava/lang/String;)V";
    private static final String SHADER_CACHE = "io/pzcore/cache/PzCoreShaderCache";

    public ModelPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "model";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel method = ClassfileSupport.method(
                model, "CreateShader", DESC
            );
            if (method == null || hasShaderCacheCall(method)) {
                return null;
            }

            CodeTransform record = ClassfileSupport.insertBeforeAll(
                element -> element instanceof ReturnInstruction ret
                    && ret.opcode() == Opcode.RETURN,
                builder -> {
                    builder.aload(0);
                    builder.aload(1);
                    ClassfileSupport.staticCall(
                        builder, SHADER_CACHE, "record",
                        "(Ljava/lang/Object;Ljava/lang/String;)V"
                    );
                }
            );

            CodeTransform guard = ClassfileSupport.prepend(builder -> {
                builder.aload(0);
                builder.aload(1);
                ClassfileSupport.staticCall(
                    builder, SHADER_CACHE, "tryHit",
                    "(Ljava/lang/Object;Ljava/lang/String;)Z"
                );
                Label proceed = builder.newLabel();
                builder.ifeq(proceed);
                builder.return_();
                builder.labelBinding(proceed);
            });

            return ClassfileSupport.method(
                "CreateShader", DESC,
                MethodTransform.transformingCode(record.andThen(guard))
            );
        }
    }

    private static boolean hasShaderCacheCall(MethodModel method) {
        if (method.code().isEmpty()) {
            return false;
        }
        for (CodeElement element : method.code().get()) {
            if (element instanceof InvokeInstruction call
                && SHADER_CACHE.equals(call.owner().asInternalName())) {
                return true;
            }
        }
        return false;
    }
}

