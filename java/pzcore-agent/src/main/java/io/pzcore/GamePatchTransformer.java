package io.pzcore;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Minimal runtime patch for the chunk I/O path.
 *
 * SafeRead is replaced with PzCoreHooks.safeRead (cache + Java fallback).
 * SafeWrite keeps its stock body; before unlocking, the written bytes are
 * handed to the cache so a reload can use them instead of reading the file.
 *
 * M0: IsoChunk.doLoadGridsquare sub-phases are timed and one profile line is
 * logged when GameLoadingState reports the load as done.
 */
public final class GamePatchTransformer implements ClassFileTransformer {
    private static final String ISO_CHUNK = "zombie/iso/IsoChunk";
    private static final String GAME_LOADING = "zombie/gameStates/GameLoadingState";
    private static final String ISO_WORLD = "zombie/iso/IsoWorld";
    private static final String ZOMBOID_FS = "zombie/ZomboidFileSystem";
    private static final String SAFE_READ_DESC =
        "(IILjava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;";
    private static final String SAFE_WRITE_DESC =
        "(IILjava/nio/ByteBuffer;)V";

    private static final String TILE_DEFS_DESC =
        "(Lzombie/iso/sprite/IsoSpriteManager;Ljava/lang/String;I)V";

    @Override
    public byte[] transform(
        ClassLoader loader,
        String className,
        Class<?> classBeingRedefined,
        ProtectionDomain protectionDomain,
        byte[] classfileBuffer
    ) {
        if (ISO_CHUNK.equals(className)) {
            return patchIsoChunk(classfileBuffer);
        }

        if (GAME_LOADING.equals(className)) {
            return patchGameLoading(classfileBuffer);
        }

        if (ISO_WORLD.equals(className)) {
            return patchIsoWorld(classfileBuffer, classBeingRedefined != null);
        }

        if (ZOMBOID_FS.equals(className)) {
            return patchZomboidFileSystem(classfileBuffer);
        }

        return null;
    }

    private static byte[] patchIsoChunk(byte[] classfileBuffer) {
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

    private static byte[] patchGameLoading(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patchedReset = false;
            boolean patchedFinish = false;

            for (MethodNode method : node.methods) {
                if ("enter".equals(method.name) && "()V".equals(method.desc)) {
                    prependStaticCall(method, "beginLoad");
                    patchedReset = true;
                } else if ("SendDone".equals(method.name)
                    && "()V".equals(method.desc)) {
                    prependStaticCall(method, "sendDone");
                    patchedFinish = true;
                }
            }

            if (!patchedReset && !patchedFinish) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);

            PzCoreLog.info(
                "patched GameLoadingState profile: beginLoad=" + patchedReset
                    + " sendDone=" + patchedFinish
            );
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("GameLoadingState profile patch failed: " + t);
            return null;
        }
    }

    private static byte[] patchIsoWorld(byte[] classfileBuffer, boolean retransform) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patchedTileCache = insertTileDefCacheHook(node);
            boolean patchedVehicleGuard = false;

            for (MethodNode method : node.methods) {
                if ("checkVehiclesZones".equals(method.name)
                    && "()V".equals(method.desc)
                    && !hasVehicleZoneGuard(method)) {
                    insertVehicleZoneGuard(method, true);
                    patchedVehicleGuard = true;
                }
            }

            if (!patchedTileCache && !patchedVehicleGuard) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES);
            node.accept(writer);

            PzCoreLog.info(
                "patched IsoWorld retransform=" + retransform
                    + " tileCacheHook=" + patchedTileCache
                    + " vehicleGuard=" + patchedVehicleGuard
            );
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoWorld patch failed: " + t);
            return null;
        }
    }

    private static boolean hasVehicleZoneGuard(MethodNode method) {
        for (org.objectweb.asm.tree.AbstractInsnNode insn
            : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreGameHooks".equals(call.owner)
                && "shouldSkipVehicleZoneCheck".equals(call.name)) {
                return true;
            }
        }

        return false;
    }

    private static void insertVehicleZoneGuard(
        MethodNode method,
        boolean useMetaGridField
    ) {
        LabelNode skip = new LabelNode();
        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        if (useMetaGridField) {
            code.add(new FieldInsnNode(
                Opcodes.GETFIELD,
                "zombie/iso/IsoWorld",
                "metaGrid",
                "Lzombie/iso/IsoMetaGrid;"
            ));
        }
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreGameHooks",
            "shouldSkipVehicleZoneCheck",
            "(Ljava/lang/Object;)Z",
            false
        ));
        code.add(new JumpInsnNode(Opcodes.IFNE, skip));

        method.instructions.insert(code);
        method.instructions.add(skip);
        method.instructions.add(new InsnNode(Opcodes.RETURN));
    }

    private static byte[] patchZomboidFileSystem(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;

            for (MethodNode method : node.methods) {
                if ("loadModTileDefPropertyStrings".equals(method.name)
                    && "()V".equals(method.desc)) {
                    InsnList code = new InsnList();
                    code.add(new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        "io/pzcore/PzCoreTileCache",
                        "save",
                        "()V",
                        false
                    ));
                    method.instructions.insert(code);
                    patched = true;
                }
            }

            if (!patched) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);

            PzCoreLog.info("patched ZomboidFileSystem tile cache");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("ZomboidFileSystem tile cache patch failed: " + t);
            return null;
        }
    }

    /**
     * Renames the stock tile-property parser and adds a small wrapper. The
     * wrapper skips only the seven base-game .tiles files when the cache is
     * warm; mod files always reach the original parser. Keeping the original
     * body intact avoids editing IsoWorld.init's large control-flow graph.
     */
    private static boolean insertTileDefCacheHook(ClassNode node) {
        for (MethodNode method : node.methods) {
            if ("pzcore$loadTileDefinitionsPropertyStrings".equals(method.name)) {
                return false;
            }
        }

        MethodNode original = null;
        for (MethodNode method : node.methods) {
            if ("LoadTileDefinitionsPropertyStrings".equals(method.name)
                && TILE_DEFS_DESC.equals(method.desc)) {
                original = method;
                break;
            }
        }

        if (original == null) {
            return false;
        }

        original.name = "pzcore$loadTileDefinitionsPropertyStrings";

        MethodNode wrapper = new MethodNode(
            original.access,
            "LoadTileDefinitionsPropertyStrings",
            TILE_DEFS_DESC,
            null,
            null
        );

        LabelNode proceed = new LabelNode();
        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 2));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreTileCache",
            "shouldSkipPropertyFile",
            "(Ljava/lang/String;)Z",
            false
        ));
        code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(proceed);
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new VarInsnNode(Opcodes.ALOAD, 1));
        code.add(new VarInsnNode(Opcodes.ALOAD, 2));
        code.add(new VarInsnNode(Opcodes.ILOAD, 3));
        code.add(new MethodInsnNode(
            Opcodes.INVOKEVIRTUAL,
            "zombie/iso/IsoWorld",
            "pzcore$loadTileDefinitionsPropertyStrings",
            TILE_DEFS_DESC,
            false
        ));
        code.add(new VarInsnNode(Opcodes.ALOAD, 2));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreTileCache",
            "afterPropertyFile",
            "(Ljava/lang/String;)V",
            false
        ));
        code.add(new InsnNode(Opcodes.RETURN));

        wrapper.instructions = code;
        wrapper.maxStack = 4;
        wrapper.maxLocals = 4;
        node.methods.add(wrapper);
        return true;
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

    private static void prependStaticCall(MethodNode method, String name) {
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
