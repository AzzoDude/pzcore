package io.pzcore.patch.game.zombie.scripting;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

/**
 * Target: {@code zombie/scripting/ScriptManager}.
 *
 * <p>Caches the script network checksum by file fingerprint so warm boots skip
 * re-reading every script file for SHA hashing.
 */
@PatchTarget(target = "zombie/scripting/ScriptManager", early = true)
public final class ScriptManagerPatch extends ClassPatch {
    private static final String CHECK = "io/pzcore/hook/PzCoreScriptChecksum";
    private static final String CS = "zombie/network/NetChecksum$Checksummer";

    public ScriptManagerPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "scriptChecksum";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var load = ClassfileSupport.method(model, "Load", "()V");
            if (load == null || ClassfileSupport.hasCall(load, CHECK, "begin")) {
                return null;
            }
            return ClassfileSupport.method(
                "Load", "()V",
                MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void accept(CodeBuilder builder, CodeElement element) {
                        if (element instanceof InvokeInstruction call
                            && CS.equals(call.owner().asInternalName())) {
                            String name = call.name().stringValue();
                            String desc = call.typeSymbol().descriptorString();
                            if ("reset".equals(name) && "()V".equals(desc)) {
                                builder.ldc("scripts");
                                ClassfileSupport.staticCall(builder, CHECK, "begin", "(Ljava/lang/String;)V");
                                builder.with(element);
                                return;
                            }
                            if ("addFile".equals(name) && "(Ljava/lang/String;Ljava/lang/String;)V".equals(desc)) {
                                ClassfileSupport.staticCall(builder, CHECK, "addFile",
                                    "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)V");
                                return;
                            }
                            if ("checksumToString".equals(name) && "()Ljava/lang/String;".equals(desc)) {
                                ClassfileSupport.staticCall(builder, CHECK, "checksumToString",
                                    "(Ljava/lang/Object;)Ljava/lang/String;");
                                return;
                            }
                        }
                        builder.with(element);
                    }
                })
            );
        }
    }
}

