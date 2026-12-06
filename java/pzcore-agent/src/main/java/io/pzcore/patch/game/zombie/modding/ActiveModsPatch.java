package io.pzcore.patch.game.zombie.modding;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchSteps;
import io.pzcore.patch.api.PatchTarget;
import java.lang.classfile.Opcode;
import java.util.List;

/** Target: {@code zombie/modding/ActiveMods}. */
@PatchTarget(target = "zombie/modding/ActiveMods", early = true)
public final class ActiveModsPatch extends ClassPatch {
    public ActiveModsPatch() {
        super(List.of(PatchSteps.prepend("activeMods", "requiresResetLua", "(Lzombie/modding/ActiveMods;)Z",
            "io/pzcore/hook/PzCoreHooks", "shouldSkipLuaReset", builder -> {
                builder.aload(0);
                ClassfileSupport.staticCall(builder, "io/pzcore/hook/PzCoreHooks", "shouldSkipLuaReset", "(Ljava/lang/Object;)Z");
                builder.ifThen(Opcode.IFNE, block -> { block.iconst_0(); block.ireturn(); });
            })));
    }
}
