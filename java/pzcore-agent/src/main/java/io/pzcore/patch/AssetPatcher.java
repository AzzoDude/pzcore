package io.pzcore.patch;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import io.pzcore.*;
import static io.pzcore.patch.PatchSupport.*;


public final class AssetPatcher {
    @PzPatch(
        id = "textureAsset",
        targets = "zombie/core/textures/TextureIDAssetManager",
        early = true,
        description = "Adaptive direct-buffer budget"
    )
    public static byte[] patchTextureAssetManager(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            for (MethodNode method : node.methods) {
                if (!"waitFileTask".equals(method.name)
                    || !"()V".equals(method.desc)) {
                    continue;
                }

                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    if (insn instanceof MethodInsnNode call
                        && "io/pzcore/PzCoreAssetBudget".equals(call.owner)) {
                        return null;
                    }
                    if (insn instanceof LdcInsnNode ldc
                        && Long.valueOf(67108864L).equals(ldc.cst)) {
                        method.instructions.set(ldc, new MethodInsnNode(
                            Opcodes.INVOKESTATIC,
                            "io/pzcore/PzCoreAssetBudget",
                            "limit",
                            "()J",
                            false
                        ));
                        patched = true;
                    }
                }
            }

            if (!patched) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info(
                "patched TextureIDAssetManager: budget="
                    + (PzCoreAssetBudget.limit() / (1024 * 1024)) + "MB"
                    + " assetThreads=" + PzCoreAssetBudget.assetThreads()
            );
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("TextureIDAssetManager patch failed: " + t);
            return null;
        }
    }

    /**
     * Widen the async file/image pool from the hardcoded 2/4 threads to the
     * core count (capped) so texture and model tasks can actually run in
     * parallel with the load.
     */
    @PzPatch(
        id = "fileSystem",
        targets = "zombie/fileSystem/FileSystemImpl",
        early = true,
        description = "Wider asset worker pool"
    )
    public static byte[] patchFileSystemImpl(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            for (MethodNode method : node.methods) {
                if (!"<init>".equals(method.name) || !"()V".equals(method.desc)) {
                    continue;
                }

                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    if (!(insn instanceof MethodInsnNode call)) {
                        continue;
                    }
                    if ("io/pzcore/PzCoreAssetBudget".equals(call.owner)) {
                        return null;
                    }
                    if ("java/util/concurrent/Executors".equals(call.owner)
                        && "newFixedThreadPool".equals(call.name)
                        && "(I)Ljava/util/concurrent/ExecutorService;".equals(call.desc)) {
                        method.instructions.insertBefore(call, new InsnNode(Opcodes.POP));
                        call.owner = "io/pzcore/PzCoreAssetBudget";
                        call.name = "assetExecutor";
                        call.desc = "()Ljava/util/concurrent/ExecutorService;";
                        patched = true;
                    }
                }
            }

            if (!patched) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info(
                "patched FileSystemImpl: assetThreads="
                    + PzCoreAssetBudget.assetThreads()
            );
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("FileSystemImpl patch failed: " + t);
            return null;
        }
    }

}
