package io.pzcore.patch.api;

import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.MethodTransform;
import java.util.function.Consumer;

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
}
