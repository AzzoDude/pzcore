package io.pzcore.patch;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import io.pzcore.*;
import static io.pzcore.patch.PatchSupport.*;


public final class ModelPatcher {
    public static byte[] patchIsoPlayer(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("<init>".equals(method.name)
                    && "(Lzombie/iso/IsoCell;Lzombie/characters/SurvivorDesc;IIIZ)V".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null) {
                return null;
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreLoadProfiler".equals(call.owner)) {
                    return null;
                }
            }

            target.instructions.insert(markInsns("playerCtorStart"));
            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    target.instructions.insertBefore(
                        insn, markInsns("playerCtorEnd")
                    );
                }
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched IsoPlayer: constructor timing");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoPlayer timing patch failed: " + t);
            return null;
        }
    }

    public static byte[] patchModel(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("CreateShader".equals(method.name)
                    && "(Ljava/lang/String;)V".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null) {
                return null;
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreShaderCache".equals(call.owner)) {
                    return null;
                }
            }

            // Record the shader after the original body created it.
            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    InsnList record = new InsnList();
                    record.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    record.add(new VarInsnNode(Opcodes.ALOAD, 1));
                    record.add(new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        "io/pzcore/PzCoreShaderCache",
                        "record",
                        "(Ljava/lang/Object;Ljava/lang/String;)V",
                        false
                    ));
                    target.instructions.insertBefore(insn, record);
                }
            }

            LabelNode proceed = new LabelNode();
            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            code.add(new VarInsnNode(Opcodes.ALOAD, 1));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreShaderCache",
                "tryHit",
                "(Ljava/lang/Object;Ljava/lang/String;)Z",
                false
            ));
            code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
            code.add(new InsnNode(Opcodes.RETURN));
            code.add(proceed);
            target.instructions.insert(code);

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES) {
                @Override
                protected String getCommonSuperClass(String type1, String type2) {
                    try {
                        return super.getCommonSuperClass(type1, type2);
                    } catch (Throwable t) {
                        return "java/lang/Object";
                    }
                }
            };
            node.accept(writer);
            PzCoreLog.info("patched Model: shader cache");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("Model shader cache patch failed: " + t);
            return null;
        }
    }

}
