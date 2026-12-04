package io.pzcore;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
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

            boolean patchedTileCache = false;
            for (MethodNode method : node.methods) {
                if ("LoadTileDefinitionsPropertyStrings".equals(method.name)
                    && TILE_DEFS_DESC.equals(method.desc)
                    && !hasTileDefSkipGuard(method)) {
                    insertTileDefSkipGuard(method);
                    patchedTileCache = true;
                }
            }
            boolean patchedItemPicker = patchItemPicker(node);
            boolean patchedPhases = patchPhaseTiming(node);
            boolean patchedVehicleGuard = false;

            for (MethodNode method : node.methods) {
                if ("checkVehiclesZones".equals(method.name)
                    && "()V".equals(method.desc)
                    && !hasVehicleZoneGuard(method)) {
                    insertVehicleZoneGuard(method, true);
                    patchedVehicleGuard = true;
                }
            }

            if (!patchedTileCache && !patchedItemPicker
                && !patchedPhases && !patchedVehicleGuard) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES);
            node.accept(writer);

            PzCoreLog.info(
                "patched IsoWorld retransform=" + retransform
                    + " tileCacheHook=" + patchedTileCache
                    + " itemPickerAsync=" + patchedItemPicker
                    + " phaseTiming=" + patchedPhases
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
     * Moves ItemPickerJava.Parse to a background thread and joins it before
     * the first Lua event that could touch the same loot tables.
     *
     * The start is placed after ZomboidGlobals.toLua() rather than at the
     * stock call site: Parse reads LuaManager.env, and toLua writes globals
     * into the same environment map. After toLua the main thread only touches
     * Java state until the OnLoadedTileDefinitions event, so the background
     * read cannot race a Lua write.
     */
    private static boolean patchItemPicker(ClassNode node) {
        MethodNode init = null;
        for (MethodNode method : node.methods) {
            if ("init".equals(method.name) && "()V".equals(method.desc)) {
                init = method;
                break;
            }
        }

        if (init == null) {
            return false;
        }

        MethodInsnNode parseCall = null;
        MethodInsnNode toLuaCall = null;
        LdcInsnNode awaitLdc = null;
        int awaitIndex = -1;

        for (int i = 0; i < init.instructions.size(); i++) {
            AbstractInsnNode insn = init.instructions.get(i);
            if (insn instanceof MethodInsnNode call) {
                if ("zombie/inventory/ItemPickerJava".equals(call.owner)
                    && "Parse".equals(call.name)
                    && "()V".equals(call.desc)) {
                    parseCall = call;
                } else if ("zombie/ZomboidGlobals".equals(call.owner)
                    && "toLua".equals(call.name)
                    && "()V".equals(call.desc)) {
                    toLuaCall = call;
                }
            } else if (insn instanceof LdcInsnNode ldc
                && "OnLoadedTileDefinitions".equals(ldc.cst)) {
                awaitLdc = ldc;
                awaitIndex = i;
            }
        }

        if (parseCall == null || toLuaCall == null || awaitLdc == null) {
            return false;
        }

        int parseIndex = init.instructions.indexOf(parseCall);
        int toLuaIndex = init.instructions.indexOf(toLuaCall);
        if (awaitIndex < toLuaIndex || parseIndex > toLuaIndex) {
            return false;
        }

        init.instructions.remove(parseCall);

        InsnList start = new InsnList();
        start.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreLoadProfiler",
            "startItemPickerParse",
            "()V",
            false
        ));
        init.instructions.insert(toLuaCall, start);

        InsnList await = new InsnList();
        await.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreLoadProfiler",
            "awaitItemPickerParse",
            "()V",
            false
        ));
        init.instructions.insertBefore(awaitLdc, await);
        return true;
    }

    /**
     * Times the serial section of IsoWorld.init after the WorldStreamer wait,
     * where roughly 1.8 s is spent with no stock log output. One summary line
     * is emitted when GameLoadingState finishes, so this adds no per-frame
     * logging.
     */
    private static boolean patchPhaseTiming(ClassNode node) {
        MethodNode init = null;
        for (MethodNode method : node.methods) {
            if ("init".equals(method.name) && "()V".equals(method.desc)) {
                init = method;
                break;
            }
        }

        if (init == null) {
            return false;
        }

        for (AbstractInsnNode insn : init.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreLoadProfiler".equals(call.owner)
                && "startPhaseTiming".equals(call.name)) {
                return false;
            }
        }

        AbstractInsnNode start = null;
        AbstractInsnNode chunkMap = null;
        AbstractInsnNode loadPlayer = null;
        AbstractInsnNode reanimated = null;
        AbstractInsnNode recipes = null;
        AbstractInsnNode survivors = null;
        AbstractInsnNode lighting = null;
        AbstractInsnNode metaTracker = null;
        AbstractInsnNode worldDict = null;
        AbstractInsnNode weather = null;

        for (AbstractInsnNode insn : init.instructions.toArray()) {
            if (insn instanceof LdcInsnNode ldc
                && "WorldStreamer.isBusy() loop end".equals(ldc.cst)) {
                AbstractInsnNode next = insn.getNext();
                while (next != null && !(next instanceof MethodInsnNode)) {
                    next = next.getNext();
                }
                start = next;
            } else if (insn instanceof MethodInsnNode call) {
                switch (call.name) {
                    case "calculateZExtentsForChunkMap" -> chunkMap = call;
                    case "LoadPlayer" -> loadPlayer = call;
                    case "loadReanimatedPlayers" -> reanimated = call;
                    case "VerifyAllCraftRecipesAreLearnable" -> recipes = call;
                    case "PopulateCellWithSurvivors" -> survivors = call;
                    case "create" -> {
                        if ("zombie/iso/LightingThread".equals(call.owner)) {
                            lighting = call;
                        }
                    }
                    case "load" -> {
                        if ("zombie/iso/MetaTracker".equals(call.owner)) {
                            metaTracker = call;
                        }
                    }
                    case "onWorldLoaded" -> worldDict = call;
                    case "initWeatherFx" -> weather = call;
                    default -> {
                    }
                }
            }
        }

        if (start == null) {
            return false;
        }

        insertMarkAfter(init, start, null);
        insertMarkAfter(init, chunkMap, "chunkMap");
        insertMarkAfter(init, loadPlayer, "loadPlayer");
        // The player block differs by branch: an existing save calls
        // LoadPlayer, a new game constructs the player and fires OnNewGame.
        // Marking right before the reanimated call captures the whole block
        // under one label instead of letting it fall into `reanimated`.
        insertMarkBefore(init, reanimated, "player");
        insertMarkAfter(init, reanimated, "reanimated");
        insertMarkAfter(init, recipes, "recipes");
        insertMarkAfter(init, survivors, "survivors");
        insertMarkAfter(init, lighting, "lighting");
        insertMarkAfter(init, metaTracker, "metaTracker");
        insertMarkAfter(init, worldDict, "worldDict");
        insertMarkAfter(init, weather, "weather");
        return true;
    }

    private static void insertMarkAfter(
        MethodNode method,
        AbstractInsnNode anchor,
        String phase
    ) {
        if (anchor == null) {
            return;
        }

        InsnList code = new InsnList();
        if (phase == null) {
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreLoadProfiler",
                "startPhaseTiming",
                "()V",
                false
            ));
        } else {
            code.add(new LdcInsnNode(phase));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreLoadProfiler",
                "mark",
                "(Ljava/lang/String;)V",
                false
            ));
        }
        method.instructions.insert(anchor, code);
    }

    private static void insertMarkBefore(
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

    private static boolean hasTileDefSkipGuard(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreTileCache".equals(call.owner)
                && "shouldSkipPropertyFile".equals(call.name)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Adds an early-return guard to the stock property parser. It must not add
     * a method: retransformation rejects class redefinition that changes the
     * method set, and IsoWorld is retransformed at beginLoad to hit the
     * runtime copy. Mod files never satisfy the cache's base-file whitelist,
     * so they always run the original body.
     */
    private static void insertTileDefSkipGuard(MethodNode method) {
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

        method.instructions.insert(code);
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
