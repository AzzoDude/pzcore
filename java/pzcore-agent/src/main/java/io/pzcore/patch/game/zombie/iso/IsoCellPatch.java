package io.pzcore.patch.game.zombie.iso;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;
import java.util.function.Predicate;

/** Target: {@code zombie/iso/IsoCell}. */
@PatchTarget(target = "zombie/iso/IsoCell", early = true)
public final class IsoCellPatch extends ClassPatch {
    private static final String PROFILER = "io/pzcore/hook/PzCoreLoadProfiler";
    private static final String LOAD_DESC = "(I)Z";

    public IsoCellPatch() {
        super(List.of(new Step()));
    }

    private record Route(
        Predicate<MethodModel> filter, MethodTransform transform
    ) {}

    private static ClassTransform routes(List<Route> routes) {
        return new ClassTransform() {
            @Override
            public void accept(ClassBuilder builder, ClassElement element) {
                if (element instanceof MethodModel method) {
                    MethodTransform combined = null;
                    for (Route route : routes) {
                        if (route.filter().test(method)) {
                            combined = combined == null
                                ? route.transform()
                                : combined.andThen(route.transform());
                        }
                    }
                    if (combined != null) {
                        builder.transformMethod(method, combined);
                        return;
                    }
                }
                builder.with(element);
            }
        };
    }

    private static Route route(
        String name, String desc, MethodTransform transform
    ) {
        return new Route(
            method -> name.equals(method.methodName().stringValue())
                && desc.equals(method.methodTypeSymbol().descriptorString()),
            transform
        );
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "isoCell";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel loadPlayer = ClassfileSupport.method(
                model, "LoadPlayer", LOAD_DESC
            );
            if (loadPlayer == null || hasProfilerCall(loadPlayer)) {
                return null;
            }

            CodeTransform code = insertAfterLastCall(
                loadPlayer, "zombie/savefile/PlayerDB",
                "importPlayersFromVehiclesDB", "()V", "playerImport"
            );
            code = chain(code, insertAfterLastCall(
                loadPlayer, "zombie/savefile/PlayerDB",
                "loadLocalPlayer", LOAD_DESC, "playerDb"
            ));
            code = chain(code, insertAfterLastCall(
                loadPlayer, "zombie/characters/IsoPlayer",
                "load", "(Ljava/nio/ByteBuffer;I)V", "playerBytes"
            ));
            code = chain(code, insertAfterLastCall(
                loadPlayer, "zombie/savefile/PlayerDB",
                "saveLocalPlayersForce", "()V", "playerSave"
            ));
            code = chain(code, insertAfterLastCall(
                loadPlayer, "zombie/savefile/PlayerDB",
                "uploadLocalPlayers2DB", "()V", "playerUpload"
            ));

            MethodTransform transform = MethodTransform.transformingCode(
                code == null ? CodeTransform.ACCEPT_ALL : code
            );
            return routes(List.of(route("LoadPlayer", LOAD_DESC, transform)));
        }
    }

    private static boolean hasProfilerCall(MethodModel method) {
        for (CodeElement element : ClassfileSupport.elements(method)) {
            if (element instanceof InvokeInstruction call
                && PROFILER.equals(call.owner().asInternalName())) {
                return true;
            }
        }
        return false;
    }

    private static CodeTransform insertAfterLastCall(
        MethodModel method, String owner, String name, String desc,
        String phase
    ) {
        int total = 0;
        for (CodeElement element : ClassfileSupport.elements(method)) {
            if (isCall(element, owner, name, desc)) {
                total++;
            }
        }
        if (total == 0) {
            return null;
        }
        int last = total;
        return new CodeTransform() {
            private int seen;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                builder.with(element);
                if (isCall(element, owner, name, desc)
                    && ++seen == last) {
                    ClassfileSupport.mark(builder, phase);
                }
            }
        };
    }

    private static boolean isCall(
        CodeElement element, String owner, String name, String desc
    ) {
        return element instanceof InvokeInstruction call
            && owner.equals(call.owner().asInternalName())
            && name.equals(call.name().stringValue())
            && desc.equals(call.typeSymbol().descriptorString());
    }

    private static CodeTransform chain(CodeTransform first, CodeTransform next) {
        if (first == null) {
            return next;
        }
        return next == null ? first : first.andThen(next);
    }
}

