package io.pzcore.patch.game.zombie.Lua;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.util.List;

/**
 * Target: {@code zombie/Lua/LuaEventManager}.
 *
 * <p>Optionally short-circuits OnLoadMapZones to a fast Java loader
 * (gated by -Dpzcore.mapzones.fast=true, default off for mod faithfulness).
 */
public final class LuaEventManagerPatch extends ClassPatch {
    private static final String TARGET = "zombie/Lua/LuaEventManager";

    public LuaEventManagerPatch() {
        super(TARGET, true, List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "mapZonesFast";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var m = ClassfileSupport.method(model, "triggerEvent", "(Ljava/lang/String;)V");
            if (m == null || ClassfileSupport.hasCall(m, "io/pzcore/hook/PzCoreMapZones", "handle")) {
                return null;
            }
            return ClassfileSupport.method(
                "triggerEvent", "(Ljava/lang/String;)V",
                MethodTransform.transformingCode(ClassfileSupport.prepend(builder -> {
                    builder.aload(0);
                    ClassfileSupport.staticCall(builder, "io/pzcore/hook/PzCoreMapZones", "handle",
                        "(Ljava/lang/String;)Z");
                    builder.ifThen(java.lang.classfile.Opcode.IFNE, b -> b.return_());
                }))
            );
        }
    }
}
