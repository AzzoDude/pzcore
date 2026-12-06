package io.pzcore.patch.game.zombie.characters;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

/** Target: {@code zombie/characters/IsoGameCharacter}. */
@PatchTarget(target = "zombie/characters/IsoGameCharacter", early = true)
public final class IsoGameCharacterPatch extends ClassPatch {
    private static final String DESC = "(Lzombie/iso/IsoCell;FFF)V";

    public IsoGameCharacterPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "gameCharacter";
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

            CodeTransform code = null;
            CodeTransform superCall = ClassfileSupport.insertAfterLast(
                method,
                ClassfileSupport.call("zombie/iso/IsoMovingObject", "<init>"),
                builder -> ClassfileSupport.mark(builder, "playerMovingSuper")
            );
            if (superCall != null) {
                code = superCall;
            }

            CodeTransform def = ClassfileSupport.insertAfter(
                ClassfileSupport.putField("def"),
                builder -> ClassfileSupport.mark(builder, "playerSpriteDef")
            );
            code = code == null ? def : code.andThen(def);

            CodeTransform state = ClassfileSupport.insertAfterLast(
                method,
                element -> element instanceof InvokeInstruction call
                    && "init".equals(call.name().stringValue())
                    && "(Lzombie/characters/IsoGameCharacter;)V".equals(
                        call.typeSymbol().descriptorString()
                    ),
                builder -> ClassfileSupport.mark(builder, "playerStateMachine")
            );
            if (state != null) {
                code = code.andThen(state);
            }

            return ClassfileSupport.method(
                "<init>", DESC, MethodTransform.transformingCode(code)
            );
        }
    }
}

