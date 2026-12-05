package io.pzcore.patch;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import io.pzcore.PzCoreLog;
import static io.pzcore.patch.PatchSupport.*;

/** Makes the menu animation warm-up and the load use the same set safely. */
public final class AnimationPatcher {
    private AnimationPatcher() {}

    @PzPatch(
        id = "animationSet",
        targets = "zombie/core/skinnedmodel/advancedanimation/AnimationSet",
        early = true,
        description = "Synchronized animation-set warm"
    )
    public static byte[] patchAnimationSet(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            for (MethodNode method : node.methods) {
                if ("GetAnimationSet".equals(method.name)
                    && "(Ljava/lang/String;Z)Lzombie/core/skinnedmodel/advancedanimation/AnimationSet;".equals(method.desc)) {
                    if ((method.access & Opcodes.ACC_SYNCHRONIZED) == 0) {
                        method.access |= Opcodes.ACC_SYNCHRONIZED;
                        patched = true;
                    }
                }
            }

            if (!patched) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched AnimationSet: synchronized warm/load");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("AnimationSet patch failed: " + t);
            return null;
        }
    }

    @PzPatch(
        id = "advancedAnimator",
        targets = "zombie/core/skinnedmodel/advancedanimation/AdvancedAnimator",
        early = true,
        description = "Wait for menu animation warm"
    )
    public static byte[] patchAdvancedAnimator(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("init".equals(method.name)
                    && "(Lzombie/core/skinnedmodel/advancedanimation/IAnimatable;Ljava/lang/String;)V".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null) {
                return null;
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreAnimationWarm".equals(call.owner)) {
                    return null;
                }
            }

            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ALOAD, 2));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreAnimationWarm",
                "awaitIfPlayer",
                "(Ljava/lang/String;)V",
                false
            ));
            target.instructions.insert(code);

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched AdvancedAnimator: wait for menu warm");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("AdvancedAnimator patch failed: " + t);
            return null;
        }
    }
}
