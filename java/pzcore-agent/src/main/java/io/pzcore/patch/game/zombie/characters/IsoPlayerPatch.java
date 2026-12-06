package io.pzcore.patch.game.zombie.characters;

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
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Target: {@code zombie/characters/IsoPlayer}. */
@PatchTarget(target = "zombie/characters/IsoPlayer", early = true)
public final class IsoPlayerPatch extends ClassPatch {
    private static final String HUMAN_DESC =
        "(Lzombie/iso/IsoCell;Lzombie/characters/SurvivorDesc;III)V";
    private static final String ZOMBIE_DESC =
        "(Lzombie/iso/IsoCell;Lzombie/characters/SurvivorDesc;IIIZ)V";
    private static final String PROFILER = "io/pzcore/hook/PzCoreLoadProfiler";

    public IsoPlayerPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "isoPlayer";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel human = ClassfileSupport.method(
                model, "<init>", HUMAN_DESC
            );
            MethodModel zombie = ClassfileSupport.method(
                model, "<init>", ZOMBIE_DESC
            );

            Map<String, MethodTransform> methods = new LinkedHashMap<>();
            if (human != null && !hasProfilerCall(human)) {
                methods.put(
                    key(human),
                    MethodTransform.transformingCode(humanCode(human))
                );
            }
            if (zombie != null && !hasProfilerCall(zombie)) {
                methods.put(
                    key(zombie),
                    MethodTransform.transformingCode(commonCode())
                );
            }
            return methods.isEmpty() ? null : dispatch(methods);
        }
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

    private static String key(MethodModel method) {
        return method.methodName().stringValue() + "\u0000"
            + method.methodTypeSymbol().descriptorString();
    }

    private static CodeTransform commonCode() {
        return ClassfileSupport.prepend(
            builder -> ClassfileSupport.mark(builder, "playerCtorStart")
        ).andThen(ClassfileSupport.insertBeforeAll(
            element -> element instanceof ReturnInstruction ret
                && ret.opcode() == Opcode.RETURN,
            builder -> ClassfileSupport.mark(builder, "playerCtorEnd")
        ));
    }

    private static CodeTransform humanCode(MethodModel method) {
        List<CodeElement> elements = ClassfileSupport.elements(method);
        int superIndex = lastIndex(elements, call(
            "zombie/characters/IsoLivingCharacter", "<init>",
            "(Lzombie/iso/IsoCell;FFF)V"
        ));
        int itemsIndex = lastIndex(elements, call(
            null, "initWornItems", "(Ljava/lang/String;)V"
        ));
        int dressIndex = lastIndex(elements, call(
            null, "Dressup", "(Lzombie/characters/SurvivorDesc;)V"
        ));
        int spritesIndex = lastIndex(elements, call(
            null, "InitSpriteParts",
            "(Lzombie/characters/SurvivorDesc;)V"
        ));
        int eventIndex = findEventTriggerIndex(elements);
        int descIndex = lastIndex(elements, call(
            "zombie/characters/SurvivorDesc", "setInstance",
            "(Lzombie/characters/IsoGameCharacter;)V"
        ));
        int contextIndex = lastIndex(elements, call(
            null, "getActionContext",
            "()Lzombie/characters/action/ActionContext;"
        ));
        int actionGroupIndex = lastIndex(elements, call(
            "zombie/characters/action/ActionGroup", "getActionGroup",
            "(Ljava/lang/String;)Lzombie/characters/action/ActionGroup;"
        ));
        int statesIndex = lastIndex(elements, call(
            null, "initializeStates", "()V"
        ));
        int fmodIndex = lastIndex(elements, call(
            null, "initFMODParameters", "()V"
        ));

        return new CodeTransform() {
            private boolean started;
            private int index;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (!started) {
                    started = true;
                    ClassfileSupport.mark(builder, "playerCtorStart");
                }
                if (index == contextIndex) {
                    ClassfileSupport.mark(builder, "playerContextStart");
                }
                if (index == statesIndex) {
                    ClassfileSupport.mark(builder, "playerStatesStart");
                }
                if (element instanceof ReturnInstruction ret
                    && ret.opcode() == Opcode.RETURN) {
                    ClassfileSupport.mark(builder, "playerCtorEnd");
                }

                builder.with(element);

                if (index == superIndex) {
                    ClassfileSupport.mark(builder, "playerSuper");
                }
                if (element instanceof FieldInstruction field
                    && field.opcode() == Opcode.PUTFIELD
                    && "baseVisual".equals(field.name().stringValue())) {
                    ClassfileSupport.mark(builder, "playerVisual");
                }
                if (index == itemsIndex) {
                    ClassfileSupport.mark(builder, "playerItems");
                }
                if (index == dressIndex) {
                    ClassfileSupport.mark(builder, "playerDress");
                }
                if (index == spritesIndex) {
                    ClassfileSupport.mark(builder, "playerSprites");
                }
                if (index == eventIndex) {
                    ClassfileSupport.mark(builder, "playerEvent");
                }
                if (index == descIndex) {
                    ClassfileSupport.mark(builder, "playerDesc");
                }
                if (index == contextIndex) {
                    ClassfileSupport.mark(builder, "playerContext");
                }
                if (index == actionGroupIndex) {
                    ClassfileSupport.mark(builder, "playerActionGroup");
                }
                if (index == statesIndex) {
                    ClassfileSupport.mark(builder, "playerStates");
                }
                if (index == fmodIndex) {
                    ClassfileSupport.mark(builder, "playerFmod");
                }
                index++;
            }
        };
    }

    private static Predicate<CodeElement> call(
        String owner, String name, String desc
    ) {
        return element -> element instanceof InvokeInstruction call
            && name.equals(call.name().stringValue())
            && (owner == null
                || owner.equals(call.owner().asInternalName()))
            && (desc == null
                || desc.equals(call.typeSymbol().descriptorString()));
    }

    private static int lastIndex(
        List<CodeElement> elements, Predicate<CodeElement> predicate
    ) {
        int found = -1;
        for (int i = 0; i < elements.size(); i++) {
            if (predicate.test(elements.get(i))) {
                found = i;
            }
        }
        return found;
    }

    private static int findEventTriggerIndex(List<CodeElement> elements) {
        for (int i = 0; i < elements.size(); i++) {
            CodeElement element = elements.get(i);
            if (!(element instanceof ConstantInstruction constant)
                || !"OnCreateLivingCharacter".equals(
                    constant.constantValue()
                )) {
                continue;
            }
            for (int j = i + 1; j < elements.size(); j++) {
                CodeElement next = elements.get(j);
                if (next instanceof InvokeInstruction call) {
                    if ("zombie/Lua/LuaEventManager".equals(
                            call.owner().asInternalName()
                        )
                        && "triggerEvent".equals(
                            call.name().stringValue()
                        )) {
                        return j;
                    }
                    break;
                }
            }
        }
        return -1;
    }

    private static boolean hasProfilerCall(MethodModel method) {
        if (method.code().isEmpty()) {
            return false;
        }
        for (CodeElement element : method.code().get()) {
            if (element instanceof InvokeInstruction call
                && PROFILER.equals(call.owner().asInternalName())) {
                return true;
            }
        }
        return false;
    }
}

