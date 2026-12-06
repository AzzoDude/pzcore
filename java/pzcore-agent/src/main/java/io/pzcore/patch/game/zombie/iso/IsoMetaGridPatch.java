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
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Target: {@code zombie/iso/IsoMetaGrid}. */
@PatchTarget(target = "zombie/iso/IsoMetaGrid")
public final class IsoMetaGridPatch extends ClassPatch {
    private static final String TARGET = "zombie/iso/IsoMetaGrid";
    private static final String LOADER =
        "zombie/iso/IsoMetaGrid$MetaGridLoaderThread";
    private static final String META_CACHE = "io/pzcore/meta/PzCoreMetaCache";
    private static final String META_GRID = "io/pzcore/meta/PzCoreMetaGrid";

    public IsoMetaGridPatch() {
        super(List.of(new Step(), new VehicleZoneStep()));
    }

    private static final class VehicleZoneStep implements PatchStep {
        @Override
        public String id() {
            return "vehicleZoneFast";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "checkVehiclesZones", "()V");
            if (method == null || ClassfileSupport.hasCall(method, "io/pzcore/hook/PzCoreGameHooks", "checkVehiclesZonesFast")) {
                return null;
            }
            return ClassfileSupport.method(
                "checkVehiclesZones", "()V",
                MethodTransform.transformingCode(ClassfileSupport.replaceBody(builder -> {
                    builder.aload(0);
                    ClassfileSupport.staticCall(builder, "io/pzcore/hook/PzCoreGameHooks",
                        "checkVehiclesZonesFast", "(Ljava/lang/Object;)V");
                    builder.return_();
                }))
            );
        }
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "metaGrid";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            int threads = metaGridThreads();
            Map<String, MethodTransform> methods = new LinkedHashMap<>();

            MethodModel init = ClassfileSupport.method(model, "<init>", "()V");
            if (init != null && threads != 8) {
                put(methods, init, replaceThreadArraySize(init, threads));
            }

            MethodModel createStep1 = ClassfileSupport.method(
                model, "CreateStep1", "()V"
            );
            if (createStep1 != null) {
                CodeTransform code = null;
                int anchor = lastIndex(
                    createStep1,
                    element -> element instanceof FieldInstruction field
                        && field.opcode() == Opcode.PUTFIELD
                        && TARGET.equals(field.owner().asInternalName())
                        && "createStartTime".equals(
                            field.name().stringValue()
                        )
                        && "J".equals(
                            field.typeSymbol().descriptorString()
                        )
                );
                if (anchor >= 0) {
                    // Run the index-based insert before the property-based
                    // transforms so the index still matches the original code.
                    code = ClassfileSupport.chain(code, insertAfterIndex(anchor, builder -> {
                        ClassfileSupport.mark(builder, "metaSetup");
                        builder.aload(0);
                        ClassfileSupport.staticCall(
                            builder, META_CACHE, "tryLoad",
                            "(Ljava/lang/Object;)Z"
                        );
                        Label proceed = builder.newLabel();
                        builder.ifeq(proceed);
                        builder.return_();
                        builder.labelBinding(proceed);
                    }));
                }
                if (threads != 8) {
                    code = ClassfileSupport.chain(code, replaceBipush8(createStep1, threads));
                    if (!hasCall(
                        createStep1, META_CACHE, "ensureThreadArray"
                    )) {
                        code = ClassfileSupport.chain(code, ClassfileSupport.prepend(builder -> {
                            builder.aload(0);
                            builder.bipush(threads);
                            ClassfileSupport.staticCall(
                                builder, META_CACHE, "ensureThreadArray",
                                "(Ljava/lang/Object;I)V"
                            );
                        }));
                    }
                }
                put(methods, createStep1, code);
            }

            MethodModel createStep2 = ClassfileSupport.method(
                model, "CreateStep2", "()V"
            );
            if (createStep2 != null) {
                CodeTransform code = null;
                int lastReturn = lastIndex(
                    createStep2,
                    element -> element instanceof ReturnInstruction ret
                        && ret.opcode() == Opcode.RETURN
                );
                if (lastReturn >= 0) {
                    code = ClassfileSupport.chain(code, insertBeforeIndex(
                        lastReturn,
                        builder -> {
                            builder.aload(0);
                            ClassfileSupport.staticCall(
                                builder, META_CACHE, "saveAsync",
                                "(Ljava/lang/Object;)V"
                            );
                        }
                    ));
                }
                if (threads != 8) {
                    code = ClassfileSupport.chain(code, replaceBipush8(createStep2, threads));
                }
                if (!hasCall(createStep2, META_CACHE, "wasLoaded")) {
                    code = ClassfileSupport.chain(code, ClassfileSupport.prepend(builder -> {
                        builder.aload(0);
                        ClassfileSupport.staticCall(
                            builder, META_CACHE, "wasLoaded",
                            "(Ljava/lang/Object;)Z"
                        );
                        Label proceed = builder.newLabel();
                        builder.ifeq(proceed);
                        builder.return_();
                        builder.labelBinding(proceed);
                    }));
                }
                put(methods, createStep2, code);
            }

            MethodModel loadCells = ClassfileSupport.method(
                model, "loadCells",
                "(Ljava/lang/String;Ljava/lang/String;"
                    + "Lzombie/util/lambda/QuadConsumer;)V"
            );
            if (loadCells != null && !hasCall(loadCells, META_GRID, null)) {
                CodeTransform code = ClassfileSupport.prepend(builder -> {
                    builder.aload(0);
                    builder.aload(1);
                    builder.aload(2);
                    builder.aload(3);
                    ClassfileSupport.staticCall(
                        builder, META_GRID, "loadCellsFast",
                        "(Ljava/lang/Object;Ljava/lang/String;"
                            + "Ljava/lang/String;Ljava/lang/Object;)Z"
                    );
                    Label proceed = builder.newLabel();
                    builder.ifeq(proceed);
                    builder.return_();
                    builder.labelBinding(proceed);
                });
                put(methods, loadCells, code);
            }

            return methods.isEmpty() ? null : dispatch(methods);
        }
    }

    private static int metaGridThreads() {
        int threads = Integer.getInteger("pzcore.metagrid.threads", 16);
        return Math.max(2, Math.min(32, threads));
    }

    private static ClassTransform dispatch(
        Map<String, MethodTransform> methods
    ) {
        return new ClassTransform() {
            @Override
            public void accept(ClassBuilder builder, ClassElement element) {
                if (element instanceof MethodModel method) {
                    MethodTransform transform = methods.get(key(method));
                    if (transform != null) {
                        builder.transformMethod(method, transform);
                        return;
                    }
                }
                builder.with(element);
            }
        };
    }

    private static void put(
        Map<String, MethodTransform> methods,
        MethodModel method,
        CodeTransform code
    ) {
        if (code != null) {
            methods.put(
                key(method), MethodTransform.transformingCode(code)
            );
        }
    }

    private static String key(MethodModel method) {
        return method.methodName().stringValue() + "\u0000"
            + method.methodTypeSymbol().descriptorString();
    }

    private static CodeTransform chain(
        CodeTransform current, CodeTransform next
    ) {
        if (next == null) {
            return current;
        }
        return current == null ? next : current.andThen(next);
    }

    private static CodeTransform insertAfterIndex(
        int index, Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            private int position;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                builder.with(element);
                if (position == index) {
                    emit.accept(builder);
                }
                position++;
            }
        };
    }

    private static CodeTransform insertBeforeIndex(
        int index, Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            private int position;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (position == index) {
                    emit.accept(builder);
                }
                builder.with(element);
                position++;
            }
        };
    }

    private static CodeTransform replaceThreadArraySize(
        MethodModel method, int threads
    ) {
        if (method.code().isEmpty()) {
            return null;
        }
        List<CodeElement> elements = method.code().get().elementList();
        boolean present = false;
        for (int i = 0; i + 1 < elements.size(); i++) {
            if (isBipush8(elements.get(i))
                && isLoaderArray(elements.get(i + 1))) {
                present = true;
                break;
            }
        }
        if (!present) {
            return null;
        }
        return new CodeTransform() {
            private CodeElement pending;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (pending != null) {
                    if (isLoaderArray(element)) {
                        builder.bipush(threads);
                        builder.with(element);
                        pending = null;
                        return;
                    }
                    builder.with(pending);
                    pending = null;
                }
                if (isBipush8(element)) {
                    pending = element;
                } else {
                    builder.with(element);
                }
            }

            @Override
            public void atEnd(CodeBuilder builder) {
                if (pending != null) {
                    builder.with(pending);
                    pending = null;
                }
            }
        };
    }

    private static CodeTransform replaceBipush8(
        MethodModel method, int threads
    ) {
        if (method.code().isEmpty()) {
            return null;
        }
        boolean present = false;
        for (CodeElement element : method.code().get()) {
            if (isBipush8(element)) {
                present = true;
                break;
            }
        }
        if (!present) {
            return null;
        }
        return new CodeTransform() {
            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (isBipush8(element)) {
                    builder.bipush(threads);
                } else {
                    builder.with(element);
                }
            }
        };
    }

    private static boolean isBipush8(CodeElement element) {
        return element instanceof ConstantInstruction constant
            && constant.opcode() == Opcode.BIPUSH
            && Integer.valueOf(8).equals(constant.constantValue());
    }

    private static boolean isLoaderArray(CodeElement element) {
        return element instanceof NewReferenceArrayInstruction array
            && LOADER.equals(array.componentType().asInternalName());
    }

    private static boolean hasCall(
        MethodModel method, String owner, String name
    ) {
        if (method.code().isEmpty()) {
            return false;
        }
        for (CodeElement element : method.code().get()) {
            if (element instanceof InvokeInstruction call
                && (owner == null
                    || owner.equals(call.owner().asInternalName()))
                && (name == null
                    || name.equals(call.name().stringValue()))) {
                return true;
            }
        }
        return false;
    }

    private static int lastIndex(
        MethodModel method, Predicate<CodeElement> predicate
    ) {
        if (method.code().isEmpty()) {
            return -1;
        }
        List<CodeElement> elements = method.code().get().elementList();
        int found = -1;
        for (int i = 0; i < elements.size(); i++) {
            if (predicate.test(elements.get(i))) {
                found = i;
            }
        }
        return found;
    }
}



