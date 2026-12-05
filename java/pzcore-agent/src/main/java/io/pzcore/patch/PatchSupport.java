package io.pzcore.patch;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

public final class PatchSupport {
    public static final String SAFE_READ_DESC =
        "(IILjava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;";
    public static final String SAFE_WRITE_DESC =
        "(IILjava/nio/ByteBuffer;)V";
    public static final String TILE_DEFS_DESC =
        "(Lzombie/iso/sprite/IsoSpriteManager;Ljava/lang/String;I)V";

    public static InsnList markInsns(String phase) {
        InsnList code = new InsnList();
        code.add(new LdcInsnNode(phase));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreLoadProfiler",
            "mark",
            "(Ljava/lang/String;)V",
            false
        ));
        return code;
    }

    /**
     * Splits the player block: playerCtorStart shows the work before the
     * constructor, playerCtorEnd the constructor itself.
     */
    public static AbstractInsnNode findLastCall(
        MethodNode method,
        String owner,
        String name,
        String desc
    ) {
        AbstractInsnNode found = null;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && name.equals(call.name)
                && (owner == null || owner.equals(call.owner))
                && (desc == null || desc.equals(call.desc))) {
                found = call;
            }
        }
        return found;
    }

    public static AbstractInsnNode findEventTrigger(MethodNode method, String event) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (!(insn instanceof LdcInsnNode ldc) || !event.equals(ldc.cst)) {
                continue;
            }

            AbstractInsnNode next = insn.getNext();
            while (next != null && !(next instanceof MethodInsnNode)) {
                next = next.getNext();
            }

            if (next instanceof MethodInsnNode call
                && "zombie/Lua/LuaEventManager".equals(call.owner)
                && "triggerEvent".equals(call.name)) {
                return call;
            }
        }
        return null;
    }

    public static void insertMarkAfter(
        MethodNode method,
        AbstractInsnNode anchor,
        String phase
    ) {
        if (anchor == null) {
            return;
        }

        InsnList code = new InsnList();
        code.add(new LdcInsnNode(phase));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreLoadProfiler",
            "mark",
            "(Ljava/lang/String;)V",
            false
        ));
        method.instructions.insert(anchor, code);
    }

    public static void insertMarkBefore(
        MethodNode method,
        AbstractInsnNode anchor,
        String phase
    ) {
        if (anchor == null) {
            return;
        }

        InsnList code = new InsnList();
        code.add(new LdcInsnNode(phase));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreLoadProfiler",
            "mark",
            "(Ljava/lang/String;)V",
            false
        ));
        method.instructions.insertBefore(anchor, code);
    }

    public static void prependStaticCall(MethodNode method, String name) {
        InsnList code = new InsnList();
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreLoadProfiler",
            name,
            "()V",
            false
        ));
        method.instructions.insert(code);
    }
}
