package io.pzcore.patch.game.zombie.characters.action;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.reflect.AccessFlag;
import java.util.List;

/** Target: {@code zombie/characters/action/ActionGroup}. */
public final class ActionGroupPatch extends ClassPatch {
    private static final String TARGET = "zombie/characters/action/ActionGroup";
    private static final String DESC =
        "(Ljava/lang/String;)Lzombie/characters/action/ActionGroup;";

    public ActionGroupPatch() {
        super(TARGET, true, List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "actionGroup";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "getActionGroup", DESC);
            if (method == null
                || method.flags().has(AccessFlag.SYNCHRONIZED)) {
                return null;
            }
            return ClassfileSupport.method(
                "getActionGroup", DESC, ClassfileSupport.synchronize()
            );
        }
    }
}
