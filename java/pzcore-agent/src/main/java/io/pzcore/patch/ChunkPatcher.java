package io.pzcore.patch;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import io.pzcore.*;
import static io.pzcore.patch.PatchSupport.*;


public final class ChunkPatcher {
    @PzPatch(
        id = "chunk",
        targets = "zombie/iso/IsoChunk",
        early = true,
        description = "Chunk cache read/write"
    )
    public static byte[] patchIsoChunk(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patchedRead = false;
            boolean patchedWrite = false;

            for (MethodNode method : node.methods) {
                if ("SafeRead".equals(method.name)
                    && SAFE_READ_DESC.equals(method.desc)) {
                    replaceSafeRead(method);
                    patchedRead = true;
                } else if ("SafeWrite".equals(method.name)
                    && SAFE_WRITE_DESC.equals(method.desc)) {
                    prependInvalidation(method);
                    instrumentWriteUnlock(method);
                    patchedWrite = true;
                }
            }

            if (!patchedRead && !patchedWrite) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);

            PzCoreLog.info(
                "patched IsoChunk: SafeRead=" + patchedRead
                    + " SafeWrite=" + patchedWrite
            );
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoChunk patch failed: " + t);
            return null;
        }
    }

    public static void replaceSafeRead(MethodNode method) {
        InsnList code = new InsnList();

        code.add(new VarInsnNode(Opcodes.ILOAD, 0));
        code.add(new VarInsnNode(Opcodes.ILOAD, 1));
        code.add(new VarInsnNode(Opcodes.ALOAD, 2));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreHooks",
            "safeRead",
            SAFE_READ_DESC,
            false
        ));
        code.add(new InsnNode(Opcodes.ARETURN));

        method.instructions = code;
        method.tryCatchBlocks.clear();
        method.localVariables = null;
        method.visibleLocalVariableAnnotations = null;
        method.invisibleLocalVariableAnnotations = null;
        method.maxStack = 3;
        method.maxLocals = 3;
    }

    public static void prependInvalidation(MethodNode method) {
        InsnList code = new InsnList();

        code.add(new VarInsnNode(Opcodes.ILOAD, 0));
        code.add(new VarInsnNode(Opcodes.ILOAD, 1));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreHooks",
            "invalidateCachedChunk",
            "(II)V",
            false
        ));

        method.instructions.insert(code);
        method.maxStack = Math.max(method.maxStack, 2);
    }

    /**
     * Runs while the chunk write lock is still held, after the file was written
     * and closed. The hook clears the old entry and caches the exact bytes that
     * were just saved (if the file length matches).
     */
    public static void instrumentWriteUnlock(MethodNode method) {
        for (org.objectweb.asm.tree.AbstractInsnNode insn
            : method.instructions.toArray()) {
            if (!(insn instanceof MethodInsnNode call)) {
                continue;
            }

            if (call.getOpcode() != Opcodes.INVOKEVIRTUAL
                || !"unlockForWriting".equals(call.name)
                || !"()V".equals(call.desc)) {
                continue;
            }

            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ILOAD, 0));
            code.add(new VarInsnNode(Opcodes.ILOAD, 1));
            code.add(new VarInsnNode(Opcodes.ALOAD, 2));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreHooks",
                "onChunkWritten",
                "(IILjava/nio/ByteBuffer;)V",
                false
            ));

            method.instructions.insertBefore(insn, code);
        }
    }

}
