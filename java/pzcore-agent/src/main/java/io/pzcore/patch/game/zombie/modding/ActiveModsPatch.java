package io.pzcore.patch.game.zombie.modding;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import io.pzcore.patch.api.PatchTarget;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.util.List;

/** Target: {@code zombie/modding/ActiveMods}. */
@PatchTarget(target = "zombie/modding/ActiveMods", early = true)
public final class ActiveModsPatch extends ClassPatch {
    private static final String DESC = "(Lzombie/modding/ActiveMods;)Z";

    public ActiveModsPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "activeMods";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "requiresResetLua", DESC);
            if (method == null
                || ClassfileSupport.hasCall(
                    method, "io/pzcore/hook/PzCoreHooks", "shouldSkipLuaReset"
                )) {
                return null;
            }
            return ClassfileSupport.method(
                "requiresResetLua", DESC,
                MethodTransform.transformingCode(ClassfileSupport.prepend(
                    builder -> {
                        builder.aload(0);
                        ClassfileSupport.staticCall(
                            builder, "io/pzcore/hook/PzCoreHooks",
                            "shouldSkipLuaReset", "(Ljava/lang/Object;)Z"
                        );
                        builder.ifThen(Opcode.IFNE, block -> {
                            block.iconst_0();
                            block.ireturn();
                        });
                    }
                ))
            );
        }
    }
}
