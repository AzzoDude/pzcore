package io.pzcore.patch.game.zombie.savefile;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import io.pzcore.patch.api.PatchTarget;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.ArrayList;
import java.util.List;

/** Target: {@code zombie/savefile/PlayerDB}. */
@PatchTarget(target = "zombie/savefile/PlayerDB", early = true)
public final class PlayerDBPatch extends ClassPatch {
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
            if (local == null || load == null || hasProfilerCall(local)) return null;

            List<ClassfileSupport.Route> routes = new ArrayList<>();
            CodeTransform localCode = ClassfileSupport.prepend(b -> ClassfileSupport.mark(b, "playerLoadStart"));
            localCode = chain(localCode, insertAfterLastCall(local, "zombie/characters/IsoPlayer", "<init>", "(Lzombie/iso/IsoCell;)V", "playerCreate"));
            routes.add(ClassfileSupport.Route.of("loadLocalPlayer", "(I)Z", MethodTransform.transformingCode(localCode)));

            CodeTransform loadCode = insertAfterLastCall(load, "zombie/savefile/PlayerDB$IPlayerStore", "load", "(Lzombie/savefile/PlayerDB$PlayerData;)Z", "playerRow");
            loadCode = chain(loadCode, insertAfterLastCall(load, "zombie/characters/IsoPlayer", "load", "(Ljava/nio/ByteBuffer;I)V", "playerBytes"));
            if (loadCode != null) {
                routes.add(ClassfileSupport.Route.of("loadPlayer", "(ILzombie/characters/IsoPlayer;)Z", MethodTransform.transformingCode(loadCode)));
            }
            return ClassfileSupport.routes(routes);
        }
    }

    private static boolean hasProfilerCall(MethodModel method) {
        for (CodeElement element : ClassfileSupport.elements(method)) {
            if (element instanceof InvokeInstruction call
                    && "io/pzcore/hook/PzCoreLoadProfiler".equals(call.owner().asInternalName())) return true;
        }
        return false;
    }

    private static CodeTransform insertAfterLastCall(MethodModel method, String owner, String name, String desc, String phase) {
        int total = 0;
        for (CodeElement element : ClassfileSupport.elements(method)) {
            if (isCall(element, owner, name, desc)) total++;
        }
        if (total == 0) return null;
        int last = total;
        return new CodeTransform() {
            private int seen;
            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                builder.with(element);
                if (isCall(element, owner, name, desc) && ++seen == last) {
                    ClassfileSupport.mark(builder, phase);
                }
            }
        };
    }

    private static boolean isCall(CodeElement element, String owner, String name, String desc) {
        return element instanceof InvokeInstruction call
            && owner.equals(call.owner().asInternalName())
            && name.equals(call.name().stringValue())
            && desc.equals(call.typeSymbol().descriptorString());
    }

    private static CodeTransform chain(CodeTransform first, CodeTransform next) {
        if (first == null) return next;
        return next == null ? first : first.andThen(next);
    }
}
