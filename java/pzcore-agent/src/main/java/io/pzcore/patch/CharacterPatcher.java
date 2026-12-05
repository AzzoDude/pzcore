package io.pzcore.patch;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import io.pzcore.PzCoreLog;
import static io.pzcore.patch.PatchSupport.*;

/** Marks inside the IsoPlayer super-constructor chain. */
public final class CharacterPatcher {
    private CharacterPatcher() {}

    @PzPatch(
        id = "movingObject",
        targets = "zombie/iso/IsoMovingObject",
        early = true,
        description = "Sprite creation timing"
    )
    public static byte[] patchIsoMovingObject(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("<init>".equals(method.name)
                    && "(Lzombie/iso/sprite/IsoSprite;Z)V".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null || hasProfiler(target)) {
                return null;
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof FieldInsnNode field
                    && field.getOpcode() == Opcodes.PUTFIELD
                    && "sprite".equals(field.name)) {
                    target.instructions.insert(insn, markInsns("playerSpriteCreate"));
                } else if (insn instanceof FieldInsnNode field
                    && field.getOpcode() == Opcodes.PUTFIELD
                    && "animationRecorder".equals(field.name)) {
                    target.instructions.insert(insn, markInsns("playerAnimRecorder"));
                }
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched IsoMovingObject: player timing");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoMovingObject timing patch failed: " + t);
            return null;
        }
    }

    @PzPatch(
        id = "gameCharacter",
        targets = "zombie/characters/IsoGameCharacter",
        early = true,
        description = "Player super-chain timing"
    )
    public static byte[] patchIsoGameCharacter(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("<init>".equals(method.name)
                    && "(Lzombie/iso/IsoCell;FFF)V".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null || hasProfiler(target)) {
                return null;
            }

            AbstractInsnNode superCall = findLastCall(
                target, "zombie/iso/IsoMovingObject", "<init>", null
            );
            if (superCall != null) {
                insertMarkAfter(target, superCall, "playerMovingSuper");
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof FieldInsnNode field
                    && field.getOpcode() == Opcodes.PUTFIELD
                    && "def".equals(field.name)) {
                    target.instructions.insert(insn, markInsns("playerSpriteDef"));
                }
            }

            AbstractInsnNode stateInit = findLastCall(
                target, null, "init", "(Lzombie/characters/IsoGameCharacter;)V"
            );
            if (stateInit != null) {
                insertMarkAfter(target, stateInit, "playerStateMachine");
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched IsoGameCharacter: player timing");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoGameCharacter timing patch failed: " + t);
            return null;
        }
    }

    private static boolean hasProfiler(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreLoadProfiler".equals(call.owner)) {
                return true;
            }
        }
        return false;
    }
}
