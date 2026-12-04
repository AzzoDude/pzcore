package io.pzcore;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Minimal runtime patch for the chunk I/O path.
 *
 * SafeRead is replaced with PzCoreHooks.safeRead (cache + Java fallback).
 * SafeWrite keeps its stock body; before unlocking, the written bytes are
 * handed to the cache so a reload can use them instead of reading the file.
 */
public final class GamePatchTransformer implements ClassFileTransformer {
    private static final String TARGET = "zombie/iso/IsoChunk";
    private static final String SAFE_READ_DESC =
        "(IILjava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;";
    private static final String SAFE_WRITE_DESC =
        "(IILjava/nio/ByteBuffer;)V";

    @Override
    public byte[] transform(
        ClassLoader loader,
        String className,
        Class<?> classBeingRedefined,
        ProtectionDomain protectionDomain,
        byte[] classfileBuffer
    ) {
        if (!TARGET.equals(className)) {
            return null;
        }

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

    private static void replaceSafeRead(MethodNode method) {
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

    private static void prependInvalidation(MethodNode method) {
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
    private static void instrumentWriteUnlock(MethodNode method) {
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
