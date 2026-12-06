package io.pzcore.patch.game.zombie.iso;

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

/** Target: {@code zombie/iso/IsoCell}. */
@PatchTarget(target = "zombie/iso/IsoCell", early = true)
public final class IsoCellPatch extends ClassPatch {
    private static final String LOAD_DESC = "(I)Z";
    private static final InvokeRef IMPORT = InvokeRef.of("zombie/savefile/PlayerDB", "importPlayersFromVehiclesDB", "()V");
    private static final InvokeRef LOAD_LOCAL = InvokeRef.of("zombie/savefile/PlayerDB", "loadLocalPlayer", LOAD_DESC);
    private static final InvokeRef PLAYER_LOAD = InvokeRef.of("zombie/characters/IsoPlayer", "load", "(Ljava/nio/ByteBuffer;I)V");
    private static final InvokeRef SAVE_FORCE = InvokeRef.of("zombie/savefile/PlayerDB", "saveLocalPlayersForce", "()V");
    private static final InvokeRef UPLOAD = InvokeRef.of("zombie/savefile/PlayerDB", "uploadLocalPlayers2DB", "()V");
    private static final InvokeRef PROFILER_MARK = InvokeRef.of("io/pzcore/hook/PzCoreLoadProfiler", "mark", "(Ljava/lang/String;)V");

    public IsoCellPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() { return "isoCell"; }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel loadPlayer = ClassfileSupport.method(model, "LoadPlayer", LOAD_DESC);
            if (loadPlayer == null) return null;

            List<CodeElement> code = ClassfileSupport.elements(loadPlayer);
            if (code.stream().anyMatch(PROFILER_MARK::matches)) return null;

            CodeTransform plan = new InjectionPlan()
                .markAfterLastCall(IMPORT, "playerImport")
                .markAfterLastCall(LOAD_LOCAL, "playerDb")
                .markAfterLastCall(PLAYER_LOAD, "playerBytes")
                .markAfterLastCall(SAVE_FORCE, "playerSave")
                .markAfterLastCall(UPLOAD, "playerUpload")
                .compile(code);

            // Optional: skip the legacy vehicle-DB player migration (can be slow).
            CodeTransform skipImport = ClassfileSupport.replaceCall(IMPORT::matches,
                b -> ClassfileSupport.staticCall(b, "io/pzcore/hook/PzCoreHooks", "importPlayersFromVehiclesDB", "(Ljava/lang/Object;)V"));

            CodeTransform combined = ClassfileSupport.chain(plan, skipImport);
            return ClassfileSupport.routes(List.of(
                ClassfileSupport.Route.of("LoadPlayer", LOAD_DESC, MethodTransform.transformingCode(combined))
            ));
        }
    }
}
