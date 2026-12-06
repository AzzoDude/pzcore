package io.pzcore.patch.game.zombie.scripting;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import io.pzcore.patch.api.PatchTarget;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.util.List;

/** Target: {@code zombie/scripting/ScriptParser}. Linear stripComments. */
@PatchTarget(target = "zombie/scripting/ScriptParser", early = true)
public final class ScriptParserPatch extends ClassPatch {
    public ScriptParserPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() { return "stripCommentsFast"; }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "stripComments", "(Ljava/lang/String;)Ljava/lang/String;");
            if (method == null || ClassfileSupport.hasCall(method, "io/pzcore/hook/PzCoreScriptParser", "stripComments")) {
                return null;
            }
            return ClassfileSupport.method("stripComments", "(Ljava/lang/String;)Ljava/lang/String;",
                MethodTransform.transformingCode(ClassfileSupport.replaceBody(b -> {
                    b.aload(0);
                    ClassfileSupport.staticCall(b, "io/pzcore/hook/PzCoreScriptParser", "stripComments", "(Ljava/lang/String;)Ljava/lang/String;");
                    b.areturn();
                })));
        }
    }
}
