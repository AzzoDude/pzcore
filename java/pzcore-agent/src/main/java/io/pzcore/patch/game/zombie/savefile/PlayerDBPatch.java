package io.pzcore.patch.game.zombie.savefile;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.InjectionPlan;
import io.pzcore.patch.api.InvokeRef;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import io.pzcore.patch.api.PatchTarget;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.util.List;

/** Target: {@code zombie/savefile/PlayerDB}. */
@PatchTarget(target = "zombie/savefile/PlayerDB", early = true)
public final class PlayerDBPatch extends ClassPatch {
    private static final InvokeRef PLAYER_CTOR = InvokeRef.of("zombie/characters/IsoPlayer", "<init>", "(Lzombie/iso/IsoCell;)V");
    private static final InvokeRef STORE_LOAD  = InvokeRef.of("zombie/savefile/PlayerDB$IPlayerStore", "load", "(Lzombie/savefile/PlayerDB$PlayerData;)Z");
    private static final InvokeRef PLAYER_LOAD = InvokeRef.of("zombie/characters/IsoPlayer", "load", "(Ljava/nio/ByteBuffer;I)V");
    private static final InvokeRef PROFILER_MARK = InvokeRef.of("io/pzcore/hook/PzCoreLoadProfiler", "mark", "(Ljava/lang/String;)V");

    public PlayerDBPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() { return "playerDb"; }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel local = ClassfileSupport.method(model, "loadLocalPlayer", "(I)Z");
            MethodModel load = ClassfileSupport.method(model, "loadPlayer", "(ILzombie/characters/IsoPlayer;)Z");
            if (local == null || load == null) return null;

            List<CodeElement> localCode = ClassfileSupport.elements(local);
            if (localCode.stream().anyMatch(PROFILER_MARK::matches)) return null;

            CodeTransform localPlan = new InjectionPlan()
                .markAfterLastCall(PLAYER_CTOR, "playerCreate")
                .compile(localCode);
            MethodTransform localTransform = MethodTransform.transformingCode(
                ClassfileSupport.chain(ClassfileSupport.prepend(b -> ClassfileSupport.mark(b, "playerLoadStart")), localPlan)
            );

            CodeTransform loadPlan = new InjectionPlan()
                .markAfterLastCall(STORE_LOAD, "playerRow")
                .markAfterLastCall(PLAYER_LOAD, "playerBytes")
                .compile(ClassfileSupport.elements(load));

            return ClassfileSupport.routes(List.of(
                ClassfileSupport.Route.of("loadLocalPlayer", "(I)Z", localTransform),
                ClassfileSupport.Route.of("loadPlayer", "(ILzombie/characters/IsoPlayer;)Z", MethodTransform.transformingCode(loadPlan))
            ));
        }
    }
}
