package io.pzcore.patch.game.zombie.savefile;

import io.pzcore.patch.api.ClassPatch;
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
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Target: {@code zombie/savefile/PlayerDB}. */
public final class PlayerDBPatch extends ClassPatch {
    private static final String TARGET = "zombie/savefile/PlayerDB";
    private static final String PROFILER = "io/pzcore/hook/PzCoreLoadProfiler";
    private static final String LOCAL_DESC = "(I)Z";
    private static final String LOAD_DESC = "(ILzombie/characters/IsoPlayer;)Z";

    public PlayerDBPatch() {
        super(TARGET, true, List.of(new Step()));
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

    /** Player construction, row read and byte load timing. */
    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "playerDb";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel local = ClassfileSupport.method(
                model, "loadLocalPlayer", LOCAL_DESC
            );
            MethodModel load = ClassfileSupport.method(
                model, "loadPlayer", LOAD_DESC
            );
            if (local == null || load == null || hasProfilerCall(local)) {
                return null;
            }

            List<Route> routes = new ArrayList<>();

            CodeTransform localCode = ClassfileSupport.prepend(
                builder -> ClassfileSupport.mark(builder, "playerLoadStart")
            );
            localCode = chain(localCode, insertAfterLastCall(
                local, "zombie/characters/IsoPlayer", "<init>",
                "(Lzombie/iso/IsoCell;)V", "playerCreate"
            ));
            routes.add(route(
                "loadLocalPlayer", LOCAL_DESC,
                MethodTransform.transformingCode(localCode)
            ));

            CodeTransform loadCode = insertAfterLastCall(
                load, "zombie/savefile/PlayerDB$IPlayerStore", "load",
                "(Lzombie/savefile/PlayerDB$PlayerData;)Z", "playerRow"
            );
            loadCode = chain(loadCode, insertAfterLastCall(
                load, "zombie/characters/IsoPlayer", "load",
                "(Ljava/nio/ByteBuffer;I)V", "playerBytes"
            ));
            if (loadCode != null) {
                routes.add(route(
                    "loadPlayer", LOAD_DESC,
                    MethodTransform.transformingCode(loadCode)
                ));
            }
            return routes(routes);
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
