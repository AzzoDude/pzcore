package io.pzcore.patch.api;

import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Small recipes for common patch shapes (less boilerplate in simple patches). */
public final class PatchSteps {
    private PatchSteps() {}

    /** Prepend code to a method if guard call is not already present. */
    public static PatchStep prepend(String id, String method, String desc,
                                    String guardOwner, String guardName,
                                    Consumer<CodeBuilder> emit) {
        return new PatchStep() {
            @Override public String id() { return id; }
            @Override
            public ClassTransform transform(PatchContext context, ClassModel model) {
                var m = ClassfileSupport.method(model, method, desc);
                if (m == null || ClassfileSupport.hasCall(m, guardOwner, guardName)) return null;
                return ClassfileSupport.method(method, desc,
                    MethodTransform.transformingCode(ClassfileSupport.prepend(emit)));
            }
        };
    }

    /** Prepend a static bool hook; return early when it returns true. */
    public static PatchStep prependBoolGuard(String id, String method, String desc,
                                             String owner, String name, String callDesc) {
        return prepend(id, method, desc, owner, name, builder -> {
            builder.aload(0);
            ClassfileSupport.staticCall(builder, owner, name, callDesc);
            builder.ifThen(java.lang.classfile.Opcode.IFNE, b -> b.return_());
        });
    }

    /** Replace method body if guard call is not already present. */
    public static PatchStep replaceBody(String id, String method, String desc,
                                        String guardOwner, String guardName,
                                        Consumer<CodeBuilder> emit) {
        return new PatchStep() {
            @Override public String id() { return id; }
            @Override
            public ClassTransform transform(PatchContext context, ClassModel model) {
                var m = ClassfileSupport.method(model, method, desc);
                if (m == null || ClassfileSupport.hasCall(m, guardOwner, guardName)) return null;
                return ClassfileSupport.method(method, desc,
                    MethodTransform.transformingCode(ClassfileSupport.replaceBody(emit)));
            }
        };
    }

    /** Prepend a void static hook call. */
    public static PatchStep prependVoid(String id, String method, String desc,
                                        String guardOwner, String guardName, String callDesc) {
        return prepend(id, method, desc, guardOwner, guardName,
            b -> ClassfileSupport.staticCall(b, guardOwner, guardName, callDesc));
    }

    /** Replace a matching invoke in a method. */
    public static PatchStep replaceCall(String id, String method, String desc,
                                        String guardOwner, String guardName,
                                        Predicate<InvokeInstruction> match,
                                        Consumer<CodeBuilder> emit) {
        return new PatchStep() {
            @Override public String id() { return id; }
            @Override
            public ClassTransform transform(PatchContext context, ClassModel model) {
                var m = ClassfileSupport.method(model, method, desc);
                if (m == null || ClassfileSupport.hasCall(m, guardOwner, guardName)) return null;
                return ClassfileSupport.method(method, desc,
                    MethodTransform.transformingCode(ClassfileSupport.replaceCall(match, emit)));
            }
        };
    }

    /**
     * Typed replace: {@code from} is swapped for a static call to {@code to}.
     * {@code to} doubles as the idempotency guard.
     */
    public static PatchStep replaceCall(String id, String method, String desc,
                                        InvokeRef from, InvokeRef to) {
        return new PatchStep() {
            @Override public String id() { return id; }
            @Override
            public ClassTransform transform(PatchContext context, ClassModel model) {
                var m = ClassfileSupport.method(model, method, desc);
                if (m == null || ClassfileSupport.hasCall(m, to)) return null;
                return ClassfileSupport.method(method, desc,
                    MethodTransform.transformingCode(ClassfileSupport.replaceCall(from,
                        b -> ClassfileSupport.staticCall(b, to.owner(), to.name(), to.desc()))));
            }
        };
    }
}
