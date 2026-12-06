package io.pzcore.patch.api;

import java.lang.classfile.AccessFlags;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodBuilder;
import java.lang.classfile.MethodElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Small, allocation-light helpers shared by every class patch. */
public final class ClassfileSupport {
    public static final int ACC_SYNCHRONIZED = 0x0020;

    private ClassfileSupport() {}

    public static ClassDesc cd(String internalName) {
        return ClassDesc.ofInternalName(internalName);
    }

    public static MethodTypeDesc mt(String descriptor) {
        return MethodTypeDesc.ofDescriptor(descriptor);
    }

    public static MethodModel method(ClassModel model, String name, String desc) {
        for (MethodModel method : model.methods()) {
            if (name.equals(method.methodName().stringValue())
                && desc.equals(method.methodTypeSymbol().descriptorString())) {
                return method;
            }
        }
        return null;
    }

    public static boolean hasCall(MethodModel method, String owner, String name) {
        if (method.code().isEmpty()) {
            return false;
        }
        for (CodeElement element : method.code().get()) {
            if (element instanceof InvokeInstruction call
                && (owner == null || owner.equals(call.owner().asInternalName()))
                && name.equals(call.name().stringValue())) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasCall(MethodModel method, InvokeRef ref) {
        if (method.code().isEmpty()) {
            return false;
        }
        for (CodeElement element : method.code().get()) {
            if (ref.matches(element)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasCall(ClassModel model, InvokeRef ref) {
        for (MethodModel method : model.methods()) {
            if (hasCall(method, ref)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasCall(ClassModel model, String owner, String name) {
        for (MethodModel method : model.methods()) {
            if (hasCall(method, owner, name)) {
                return true;
            }
        }
        return false;
    }

    public static void staticCall(
        CodeBuilder builder, String owner, String name, String desc
    ) {
        builder.invokestatic(cd(owner), name, mt(desc));
    }

    public static void virtualCall(
        CodeBuilder builder, String owner, String name, String desc
    ) {
        builder.invokevirtual(cd(owner), name, mt(desc));
    }

    public static void mark(CodeBuilder builder, String phase) {
        builder.ldc(phase);
        staticCall(builder, "io/pzcore/hook/PzCoreLoadProfiler", "mark",
            "(Ljava/lang/String;)V");
    }

    public static ClassTransform method(
        String name, String desc, MethodTransform transform
    ) {
        return ClassTransform.transformingMethods(
            method -> name.equals(method.methodName().stringValue())
                && desc.equals(method.methodTypeSymbol().descriptorString()),
            transform
        );
    }

    public static ClassTransform methods(
        Predicate<MethodModel> predicate, MethodTransform transform
    ) {
        return ClassTransform.transformingMethods(predicate, transform);
    }

    public static ClassTransform body(
        String name, String desc, Consumer<CodeBuilder> emit
    ) {
        return method(name, desc, MethodTransform.transformingCode(replaceBody(emit)));
    }

    public static CodeTransform replaceBody(Consumer<CodeBuilder> emit) {
        return new CodeTransform() {
            private boolean written;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (!written) {
                    written = true;
                    emit.accept(builder);
                }
            }
        };
    }

    public static CodeTransform prepend(Consumer<CodeBuilder> emit) {
        return new CodeTransform() {
            private boolean written;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (!written) {
                    written = true;
                    emit.accept(builder);
                }
                builder.with(element);
            }
        };
    }

    public static CodeTransform insertAfter(
        Predicate<CodeElement> match, Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            private boolean done;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                builder.with(element);
                if (!done && match.test(element)) {
                    done = true;
                    emit.accept(builder);
                }
            }
        };
    }

    public static CodeTransform insertBefore(
        Predicate<CodeElement> match, Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            private boolean done;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (!done && match.test(element)) {
                    done = true;
                    emit.accept(builder);
                }
                builder.with(element);
            }
        };
    }

    /** Inserts after the last element in the method that matches. */
    public static CodeTransform insertAfterLast(
        MethodModel method, Predicate<CodeElement> match,
        Consumer<CodeBuilder> emit
    ) {
        CodeElement last = null;
        if (method.code().isPresent()) {
            for (CodeElement element : method.code().get()) {
                if (match.test(element)) {
                    last = element;
                }
            }
        }
        return last == null ? null : insertAfterElement(last, emit);
    }

    /** Inserts after one specific element instance. */
    public static CodeTransform insertAfterElement(
        CodeElement target, Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            private boolean done;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                builder.with(element);
                if (!done && element == target) {
                    done = true;
                    emit.accept(builder);
                }
            }
        };
    }

    /** Inserts before every matching element, not just the first. */
    public static CodeTransform insertBeforeAll(
        Predicate<CodeElement> match, Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (match.test(element)) {
                    emit.accept(builder);
                }
                builder.with(element);
            }
        };
    }

    /** Inserts after the second predicate that follows the first. */
    public static CodeTransform insertAfterSequence(
        Predicate<CodeElement> first, Predicate<CodeElement> second,
        Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            private boolean seenFirst;
            private boolean done;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                builder.with(element);
                if (done) {
                    return;
                }
                if (!seenFirst && first.test(element)) {
                    seenFirst = true;
                } else if (seenFirst && second.test(element)) {
                    done = true;
                    emit.accept(builder);
                }
            }
        };
    }

    public static CodeTransform replaceConstant(
        ConstantDesc value, Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (element instanceof ConstantInstruction constant
                    && value.equals(constant.constantValue())) {
                    emit.accept(builder);
                } else {
                    builder.with(element);
                }
            }
        };
    }

    public static CodeTransform replaceCall(
        Predicate<InvokeInstruction> match, Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (element instanceof InvokeInstruction call && match.test(call)) {
                    emit.accept(builder);
                } else {
                    builder.with(element);
                }
            }
        };
    }

    public static CodeTransform replaceCall(
        InvokeRef from, Consumer<CodeBuilder> emit
    ) {
        return replaceCall(from::matches, emit);
    }

    public static Predicate<CodeElement> putField(String name) {
        return element -> element instanceof FieldInstruction field
            && field.opcode() == Opcode.PUTFIELD
            && name.equals(field.name().stringValue());
    }

    public static Predicate<CodeElement> call(String owner, String name) {
        return element -> element instanceof InvokeInstruction call
            && (owner == null || owner.equals(call.owner().asInternalName()))
            && name.equals(call.name().stringValue());
    }

    public static MethodTransform synchronize() {
        return new MethodTransform() {
            @Override
            public void accept(MethodBuilder builder, MethodElement element) {
                if (element instanceof AccessFlags flags) {
                    int value = flags.flagsMask();
                    if ((value & ACC_SYNCHRONIZED) == 0) {
                        builder.withFlags(value | ACC_SYNCHRONIZED);
                    } else {
                        builder.with(flags);
                    }
                } else {
                    builder.with(element);
                }
            }
        };
    }

    public static ClassTransform addField(
        String name, ClassDesc type, int flags
    ) {
        return ClassTransform.endHandler(
            builder -> builder.withField(name, type, flags)
        );
    }

    public static ClassTransform addMethod(
        String name, String desc, int flags, Consumer<CodeBuilder> emit
    ) {
        return ClassTransform.endHandler(
            builder -> builder.withMethodBody(name, mt(desc), flags, emit)
        );
    }

    public static void newObject(CodeBuilder builder, String owner) {
        builder.new_(cd(owner));
        builder.dup();
    }

    public static void construct(CodeBuilder builder, String owner, String desc) {
        builder.invokespecial(cd(owner), "<init>", mt(desc));
    }

    public static List<CodeElement> elements(MethodModel method) {
        return method.code().map(code -> code.elementList())
            .orElse(List.of());
    }

    public record Route(Predicate<MethodModel> filter, MethodTransform transform) {
        public static Route of(String name, String desc, MethodTransform transform) {
            return new Route(
                method -> name.equals(method.methodName().stringValue())
                    && desc.equals(method.methodTypeSymbol().descriptorString()),
                transform
            );
        }

        public static Route ofCode(String name, String desc, CodeTransform code) {
            return of(name, desc, MethodTransform.transformingCode(code));
        }
    }

    /** Apply multiple method transforms in one class transform. */
    public static ClassTransform routes(List<Route> routes) {
        return new ClassTransform() {
            @Override
            public void accept(ClassBuilder builder, ClassElement element) {
                if (element instanceof MethodModel method) {
                    MethodTransform combined = null;
                    for (Route route : routes) {
                        if (route.filter().test(method)) {
                            combined = combined == null ? route.transform() : combined.andThen(route.transform());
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

    public static boolean isCall(CodeElement element, String owner, String name, String desc) {
        return element instanceof InvokeInstruction call
            && owner.equals(call.owner().asInternalName())
            && name.equals(call.name().stringValue())
            && desc.equals(call.typeSymbol().descriptorString());
    }

    public static CodeTransform chain(CodeTransform first, CodeTransform next) {
        if (first == null) return next;
        return next == null ? first : first.andThen(next);
    }

    /** Emit extra code after the element at {@code index}. */
    public static CodeTransform insertAfterIndex(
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

    /** Emit extra code before the element at {@code index}. */
    public static CodeTransform insertBeforeIndex(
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

    /** Index of the last element matching {@code match}, or -1. */
    public static int lastIndex(
        List<CodeElement> elements, Predicate<CodeElement> match
    ) {
        int found = -1;
        for (int i = 0; i < elements.size(); i++) {
            if (match.test(elements.get(i))) {
                found = i;
            }
        }
        return found;
    }

    /** Index of the last element matching {@code match}, or -1. */
    public static int lastIndex(
        MethodModel method, Predicate<CodeElement> match
    ) {
        return lastIndex(elements(method), match);
    }

    /** Insert mark/callback after the last matching invoke in a method. */
    /** Replace every bipush `from` with bipush/sipush `to`. */
    public static CodeTransform replaceBipush(int from, int to) {
        return new CodeTransform() {
            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (element instanceof ConstantInstruction c
                    && c.opcode() == Opcode.BIPUSH
                    && c.constantValue().equals(from)) {
                    if (to >= -128 && to <= 127) builder.bipush(to);
                    else builder.sipush(to);
                } else {
                    builder.with(element);
                }
            }
        };
    }

    /** Replace every bipush `from` with a static call that pushes the value. */
    public static CodeTransform replaceBipushWithCall(
        int from, String owner, String name, String desc
    ) {
        return new CodeTransform() {
            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (element instanceof ConstantInstruction c
                    && c.opcode() == Opcode.BIPUSH
                    && c.constantValue().equals(from)) {
                    staticCall(builder, owner, name, desc);
                } else {
                    builder.with(element);
                }
            }
        };
    }

    public static CodeTransform insertAfterLastCall(MethodModel method, String owner, String name, String desc, Consumer<CodeBuilder> emit) {
        int total = 0;
        for (CodeElement element : elements(method)) {
            if (isCall(element, owner, name, desc)) total++;
        }
        if (total == 0) return null;
        int last = total;
        return new CodeTransform() {
            private int seen;
            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                builder.with(element);
                if (isCall(element, owner, name, desc) && ++seen == last) emit.accept(builder);
            }
        };
    }
}
