package io.pzcore;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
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
    private static final String ISO_CELL = "zombie/iso/IsoCell";
    private static final String PLAYER_DB = "zombie/savefile/PlayerDB";
    private static final String ZOMBOID_FS = "zombie/ZomboidFileSystem";
    private static final String TIS_LOGO = "zombie/gameStates/TISLogoState";
    private static final String MAIN_SCREEN = "zombie/gameStates/MainScreenState";
    private static final String ISO_META_GRID = "zombie/iso/IsoMetaGrid";
    private static final String META_GRID_THREAD =
        "zombie/iso/IsoMetaGrid$MetaGridLoaderThread";
    private static final String ACTIVE_MODS = "zombie/modding/ActiveMods";
    private static final String TEXTURE_ASSET =
        "zombie/core/textures/TextureIDAssetManager";
    private static final String FILE_SYSTEM_IMPL =
        "zombie/fileSystem/FileSystemImpl";
    private static final String LUA_MANAGER = "zombie/Lua/LuaManager";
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

        if (ISO_CELL.equals(className)) {
            return patchIsoCell(classfileBuffer);
        }

        if (PLAYER_DB.equals(className)) {
            return patchPlayerDb(classfileBuffer);
        }

        if (TIS_LOGO.equals(className) || MAIN_SCREEN.equals(className)) {
            return patchStartupIdle(classfileBuffer);
        }

        if (ISO_META_GRID.equals(className)) {
            return patchIsoMetaGrid(classfileBuffer);
        }

        if (META_GRID_THREAD.equals(className)) {
            return patchMetaGridThread(classfileBuffer);
        }

        if (ACTIVE_MODS.equals(className)) {
            return patchActiveMods(classfileBuffer);
        }

        if (TEXTURE_ASSET.equals(className)) {
            return patchTextureAssetManager(classfileBuffer);
        }

        if (FILE_SYSTEM_IMPL.equals(className)) {
            return patchFileSystemImpl(classfileBuffer);
        }

        if (LUA_MANAGER.equals(className)) {
            return patchLuaManager(classfileBuffer);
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

    /**
     * Attributes the silent tail of LoadPlayer: the stock map_p.bin path is
     * fast, but a missing map_p.bin runs importPlayersFromVehiclesDB() and
     * loadLocalPlayer(), which can block for many seconds. Phase marks split
     * those calls and the IsoPlayer byte load on the file path.
     */
    private static byte[] patchIsoCell(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode loadPlayer = null;
            for (MethodNode method : node.methods) {
                if ("LoadPlayer".equals(method.name) && "(I)Z".equals(method.desc)) {
                    loadPlayer = method;
                    break;
                }
            }

            if (loadPlayer == null) {
                return null;
            }

            for (AbstractInsnNode insn : loadPlayer.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreLoadProfiler".equals(call.owner)) {
                    return null;
                }
            }

            insertCallMark(loadPlayer, "zombie/savefile/PlayerDB", "importPlayersFromVehiclesDB", "()V", "playerImport");
            insertCallMark(loadPlayer, "zombie/savefile/PlayerDB", "loadLocalPlayer", "(I)Z", "playerDb");
            insertCallMark(loadPlayer, "zombie/characters/IsoPlayer", "load", "(Ljava/nio/ByteBuffer;I)V", "playerBytes");
            insertCallMark(loadPlayer, "zombie/savefile/PlayerDB", "saveLocalPlayersForce", "()V", "playerSave");
            insertCallMark(loadPlayer, "zombie/savefile/PlayerDB", "uploadLocalPlayers2DB", "()V", "playerUpload");

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched IsoCell: LoadPlayer timing");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoCell patch failed: " + t);
            return null;
        }
    }

    private static void insertCallMark(
        MethodNode method,
        String owner,
        String name,
        String desc,
        String phase
    ) {
        AbstractInsnNode anchor = findLastCall(method, owner, name, desc);
        if (anchor != null) {
            insertMarkAfter(method, anchor, phase);
        }
    }

    private static int metaGridThreads() {
        int threads = Integer.getInteger("pzcore.metagrid.threads", 16);
        return Math.max(2, Math.min(32, threads));
    }

    private static byte[] patchIsoMetaGrid(byte[] classfileBuffer) {
        try {
            int threads = metaGridThreads();

            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            for (MethodNode method : node.methods) {
                if ("<init>".equals(method.name) && "()V".equals(method.desc)) {
                    if (threads != 8) {
                        patched |= replaceThreadArraySize(method, threads);
                    }
                } else if ("CreateStep1".equals(method.name)
                    && "()V".equals(method.desc)) {
                    if (threads != 8) {
                        patched |= replaceBipush8(method, threads);
                        patched |= insertThreadArrayGuard(method, threads);
                    }
                    patched |= insertMetaCacheLoad(method);
                } else if ("CreateStep2".equals(method.name)
                    && "()V".equals(method.desc)) {
                    if (threads != 8) {
                        patched |= replaceBipush8(method, threads);
                    }
                    patched |= insertMetaCacheSkip(method);
                    patched |= insertMetaCacheSave(method);
                }
            }

            if (!patched) {
                return null;
            }

            // The early-return guards add new branch targets, so the whole
            // frame table must be regenerated (COMPUTE_MAXS alone leaves the
            // verifier without a frame at the new labels).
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
            PzCoreLog.info("patched IsoMetaGrid: threads=" + threads + " metaCache=true");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoMetaGrid patch failed: " + t);
            return null;
        }
    }

    private static boolean insertThreadArrayGuard(MethodNode method, int threads) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreMetaCache".equals(call.owner)
                && "ensureThreadArray".equals(call.name)) {
                return false;
            }
        }

        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new IntInsnNode(Opcodes.BIPUSH, threads));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreMetaCache",
            "ensureThreadArray",
            "(Ljava/lang/Object;I)V",
            false
        ));
        method.instructions.insert(code);
        return true;
    }

    private static boolean insertMetaCacheLoad(MethodNode method) {
        AbstractInsnNode anchor = null;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof FieldInsnNode field
                && field.getOpcode() == Opcodes.PUTFIELD
                && "zombie/iso/IsoMetaGrid".equals(field.owner)
                && "createStartTime".equals(field.name)
                && "J".equals(field.desc)) {
                anchor = field;
            }
        }
        if (anchor == null) {
            return false;
        }

        LabelNode proceed = new LabelNode();
        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreMetaCache",
            "tryLoad",
            "(Ljava/lang/Object;)Z",
            false
        ));
        code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(proceed);
        method.instructions.insert(anchor, code);
        return true;
    }

    private static boolean insertMetaCacheSkip(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreMetaCache".equals(call.owner)
                && "wasLoaded".equals(call.name)) {
                return false;
            }
        }

        LabelNode proceed = new LabelNode();
        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreMetaCache",
            "wasLoaded",
            "(Ljava/lang/Object;)Z",
            false
        ));
        code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(proceed);
        method.instructions.insert(code);
        return true;
    }

    private static boolean insertMetaCacheSave(MethodNode method) {
        AbstractInsnNode lastReturn = null;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn.getOpcode() == Opcodes.RETURN) {
                lastReturn = insn;
            }
        }
        if (lastReturn == null) {
            return false;
        }

        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreMetaCache",
            "saveAsync",
            "(Ljava/lang/Object;)V",
            false
        ));
        method.instructions.insertBefore(lastReturn, code);
        return true;
    }

    private static boolean replaceThreadArraySize(MethodNode method, int threads) {
        boolean patched = false;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof IntInsnNode push
                && push.getOpcode() == Opcodes.BIPUSH
                && push.operand == 8) {
                AbstractInsnNode next = push.getNext();
                if (next instanceof TypeInsnNode array
                    && array.getOpcode() == Opcodes.ANEWARRAY
                    && "zombie/iso/IsoMetaGrid$MetaGridLoaderThread".equals(array.desc)) {
                    push.operand = threads;
                    patched = true;
                }
            }
        }
        return patched;
    }

    private static boolean replaceBipush8(MethodNode method, int threads) {
        boolean patched = false;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof IntInsnNode push
                && push.getOpcode() == Opcodes.BIPUSH
                && push.operand == 8) {
                push.operand = threads;
                patched = true;
            }
        }
        return patched;
    }

    private static byte[] patchMetaGridThread(byte[] classfileBuffer) {
        try {
            int threads = metaGridThreads();
            if (threads == 8) {
                return null;
            }

            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            for (MethodNode method : node.methods) {
                if (!"runInner".equals(method.name) || !"()V".equals(method.desc)) {
                    continue;
                }

                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    if (insn instanceof IincInsnNode inc
                        && inc.var == 1
                        && inc.incr == 8) {
                        inc.incr = threads;
                        patched = true;
                    }
                }
            }

            if (!patched) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched MetaGridLoaderThread: stride=" + threads);
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("MetaGridLoaderThread patch failed: " + t);
            return null;
        }
    }

    /**
     * Starts the low-priority prefetch while the game is idle: at the TIS/Bink
     * logos and again at the main menu. MainScreenState is the fallback for
     * mods or launch options that skip the logos. Idempotent on the Java side.
     */
    private static byte[] patchStartupIdle(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode enter = null;
            for (MethodNode method : node.methods) {
                if ("enter".equals(method.name) && "()V".equals(method.desc)) {
                    enter = method;
                    break;
                }
            }

            if (enter == null) {
                return null;
            }

            for (AbstractInsnNode insn : enter.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreAgent".equals(call.owner)
                    && "startLoadPrefetch".equals(call.name)) {
                    return null;
                }
            }

            InsnList code = new InsnList();
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreAgent",
                "startLoadPrefetch",
                "()V",
                false
            ));
            enter.instructions.insert(code);

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched " + node.name + ": idle prefetch");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("startup idle patch failed: " + t);
            return null;
        }
    }

    private static byte[] patchPlayerDb(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode local = null;
            MethodNode load = null;
            for (MethodNode method : node.methods) {
                if ("loadLocalPlayer".equals(method.name) && "(I)Z".equals(method.desc)) {
                    local = method;
                } else if ("loadPlayer".equals(method.name)
                    && "(ILzombie/characters/IsoPlayer;)Z".equals(method.desc)) {
                    load = method;
                }
            }

            if (local == null || load == null) {
                return null;
            }

            for (AbstractInsnNode insn : local.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreLoadProfiler".equals(call.owner)) {
                    return null;
                }
            }

            // Split the two-second loadLocalPlayer call into player object
            // construction, the SQLite row read and the player byte load.
            insertCallMark(
                local, "zombie/characters/IsoPlayer", "<init>",
                "(Lzombie/iso/IsoCell;)V", "playerCreate"
            );
            insertCallMark(
                load, "zombie/savefile/PlayerDB$IPlayerStore", "load",
                "(Lzombie/savefile/PlayerDB$PlayerData;)Z", "playerRow"
            );
            insertCallMark(
                load, "zombie/characters/IsoPlayer", "load",
                "(Ljava/nio/ByteBuffer;I)V", "playerBytes"
            );

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched PlayerDB: player timing");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("PlayerDB patch failed: " + t);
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
            boolean patchedCollision = patchAsyncCollision(node);
            boolean patchedMetaGrid = false;
            boolean patchedVehicleGuard = false;

            for (MethodNode method : node.methods) {
                if ("init".equals(method.name)
                    && "()V".equals(method.desc)
                    && insertMetaGridRetransform(method)) {
                    patchedMetaGrid = true;
                }
                if ("checkVehiclesZones".equals(method.name)
                    && "()V".equals(method.desc)
                    && !hasVehicleZoneGuard(method)) {
                    insertVehicleZoneGuard(method, true);
                    patchedVehicleGuard = true;
                }
            }

            if (!patchedTileCache && !patchedItemPicker
                && !patchedPhases && !patchedCollision && !patchedMetaGrid
                && !patchedVehicleGuard) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES);
            node.accept(writer);

            PzCoreLog.info(
                "patched IsoWorld retransform=" + retransform
                    + " tileCacheHook=" + patchedTileCache
                    + " itemPickerAsync=" + patchedItemPicker
                    + " phaseTiming=" + patchedPhases
                    + " collisionAsync=" + patchedCollision
                    + " metaGridRetransform=" + patchedMetaGrid
                    + " vehicleGuard=" + patchedVehicleGuard
            );
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoWorld patch failed: " + t);
            return null;
        }
    }

    private static boolean insertMetaGridRetransform(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreAgent".equals(call.owner)
                && "retransformMetaGrid".equals(call.name)) {
                return false;
            }
        }

        AbstractInsnNode createStep1 = null;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "zombie/iso/IsoMetaGrid".equals(call.owner)
                && "CreateStep1".equals(call.name)
                && "()V".equals(call.desc)) {
                createStep1 = call;
            }
        }
        if (createStep1 == null) {
            return false;
        }

        // this.metaGrid.CreateStep1() -> aload_0 / getfield metaGrid / invoke.
        // Insert before the aload so the injected call runs with an empty
        // operand stack, on every path that reaches the call.
        AbstractInsnNode getfield = createStep1.getPrevious();
        while (getfield != null && getfield.getOpcode() < 0) {
            getfield = getfield.getPrevious();
        }
        if (!(getfield instanceof FieldInsnNode field)
            || field.getOpcode() != Opcodes.GETFIELD
            || !"metaGrid".equals(field.name)) {
            return false;
        }

        AbstractInsnNode load = getfield.getPrevious();
        while (load != null && load.getOpcode() < 0) {
            load = load.getPrevious();
        }
        if (!(load instanceof VarInsnNode var)
            || var.getOpcode() != Opcodes.ALOAD
            || var.var != 0) {
            return false;
        }

        InsnList code = new InsnList();
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreAgent",
            "retransformMetaGrid",
            "()V",
            false
        ));
        method.instructions.insertBefore(load, code);
        return true;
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

    /**
     * Skips PZ's full Lua/registry reset when the save differs from the
     * loaded mod set only by PzCore. PzCore has no world content, so the
     * reset is pure menu latency on every Continue.
     */
    private static byte[] patchActiveMods(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("requiresResetLua".equals(method.name)
                    && "(Lzombie/modding/ActiveMods;)Z".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null) {
                return null;
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreHooks".equals(call.owner)
                    && "shouldSkipLuaReset".equals(call.name)) {
                    return null;
                }
            }

            LabelNode proceed = new LabelNode();
            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreHooks",
                "shouldSkipLuaReset",
                "(Ljava/lang/Object;)Z",
                false
            ));
            code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
            code.add(new InsnNode(Opcodes.ICONST_0));
            code.add(new InsnNode(Opcodes.IRETURN));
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
            PzCoreLog.info("patched ActiveMods: skip PzCore-only Lua reset");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("ActiveMods patch failed: " + t);
            return null;
        }
    }

    /**
     * Vanilla sleeps asset workers whenever more than 64 MB of direct image
     * buffers are live. That gate, not disk or CPU, is the asset barrier on a
     * large tile-pack list. Replace the literal with a heap-scaled budget.
     */
    private static byte[] patchTextureAssetManager(byte[] classfileBuffer) {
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
    private static byte[] patchFileSystemImpl(byte[] classfileBuffer) {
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

    private static byte[] patchLuaManager(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("searchFolders".equals(method.name)
                    && "(Ljava/net/URI;Ljava/io/File;)V".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null) {
                return null;
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreLuaScan".equals(call.owner)) {
                    return null;
                }
            }

            LabelNode proceed = new LabelNode();
            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            code.add(new VarInsnNode(Opcodes.ALOAD, 1));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreLuaScan",
                "scan",
                "(Ljava/net/URI;Ljava/io/File;)Z",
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
            PzCoreLog.info("patched LuaManager: one path resolution per directory");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("LuaManager patch failed: " + t);
            return null;
        }
    }

    private static byte[] patchZomboidFileSystem(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            boolean modWalk = false;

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
                } else if ("loadMod".equals(method.name)
                    && "(Ljava/lang/String;)V".equals(method.desc)) {
                    modWalk |= insertModWalkLoadMod(method);
                } else if ("searchFolders".equals(method.name)
                    && "(Ljava/io/File;)V".equals(method.desc)) {
                    modWalk |= insertModWalkServe(method);
                }
            }

            patched |= modWalk;

            if (!patched) {
                return null;
            }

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

            PzCoreLog.info(
                "patched ZomboidFileSystem: tileCache=true modWalk=" + modWalk
            );
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("ZomboidFileSystem patch failed: " + t);
            return null;
        }
    }

    private static boolean insertModWalkLoadMod(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreModWalk".equals(call.owner)) {
                return false;
            }
        }

        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new VarInsnNode(Opcodes.ALOAD, 1));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreModWalk",
            "enterMod",
            "(Ljava/lang/Object;Ljava/lang/String;)V",
            false
        ));
        method.instructions.insert(code);
        return true;
    }

    private static boolean insertModWalkServe(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreModWalk".equals(call.owner)) {
                return false;
            }
        }

        LabelNode proceed = new LabelNode();
        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new VarInsnNode(Opcodes.ALOAD, 1));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreModWalk",
            "serve",
            "(Ljava/lang/Object;Ljava/io/File;)Z",
            false
        ));
        code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(proceed);
        method.instructions.insert(code);
        return true;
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
                && ("startPhaseTiming".equals(call.name)
                    || "mark".equals(call.name))) {
                return false;
            }
        }

        // Ordered boundaries spanning the whole load, not just the tail after
        // WorldStreamer. Each label names the segment that ends at its anchor.
        // Duplicate calls (the seven tile files) use the last occurrence.
        MarkRule[] rules = {
            new MarkRule("metaScan", "zombie/iso/IsoMetaGrid", "CreateStep1", "()V"),
            new MarkRule("tileProps", "zombie/iso/IsoWorld", "LoadTileDefinitionsPropertyStrings", TILE_DEFS_DESC),
            new MarkRule("tileModProps", "zombie/ZomboidFileSystem", "loadModTileDefPropertyStrings", "()V"),
            new MarkRule("tileCustomProps", "zombie/iso/IsoWorld", "SetCustomPropertyValues", "()V"),
            new MarkRule("tileLookup", "zombie/iso/IsoWorld", "GenerateTilePropertyLookupTables", "()V"),
            new MarkRule("tileBinary", "zombie/iso/IsoWorld", "LoadTileDefinitions", TILE_DEFS_DESC),
            new MarkRule("tileModDefs", "zombie/ZomboidFileSystem", "loadModTileDefs", "()V"),
            new MarkRule("metaWait", "zombie/iso/IsoMetaGrid", "CreateStep2", "()V"),
            new MarkRule("metaLoad", "zombie/iso/IsoMetaGrid", "load", "()V"),
            new MarkRule("metaCells", "zombie/iso/IsoMetaGrid", "loadCells", "(Ljava/lang/String;Ljava/lang/String;Lzombie/util/lambda/QuadConsumer;)V"),
            new MarkRule("zoneFiles", "zombie/iso/IsoMetaGrid", "processZones", "()V"),
            new MarkRule("itemConfig", "zombie/inventory/ItemConfigurator", "Preprocess", "()V"),
            new MarkRule("mapCollision", "zombie/MapCollisionData", "init", "(Lzombie/iso/IsoMetaGrid;)V"),
            new MarkRule("worldStreamerCreate", "zombie/iso/WorldStreamer", "create", "()V"),
            new MarkRule("chunkMap", "zombie/iso/IsoChunkMap", "calculateZExtentsForChunkMap", "()V"),
            new MarkRule("recipes", null, "VerifyAllCraftRecipesAreLearnable", null),
            new MarkRule("survivors", null, "PopulateCellWithSurvivors", null),
            new MarkRule("worldDict", null, "onWorldLoaded", null),
            new MarkRule("weather", null, "initWeatherFx", null),
        };

        boolean any = false;
        for (MarkRule rule : rules) {
            AbstractInsnNode anchor = findLastCall(init, rule.owner, rule.name, rule.desc);
            if (anchor != null) {
                insertMarkAfter(init, anchor, rule.phase);
                any = true;
            }
        }

        AbstractInsnNode mapZonesLua = findEventTrigger(init, "OnLoadMapZones");
        if (mapZonesLua != null) {
            insertMarkAfter(init, mapZonesLua, "mapZonesLua");
            any = true;
        }

        AbstractInsnNode loadedMapZones = findEventTrigger(init, "OnLoadedMapZones");
        if (loadedMapZones != null) {
            insertMarkAfter(init, loadedMapZones, "mapZonesDone");
            any = true;
        }

        AbstractInsnNode lighting = findLastCall(
            init, "zombie/iso/LightingThread", "create", "()V"
        );
        if (lighting != null) {
            insertMarkAfter(init, lighting, "lighting");
            any = true;
        }

        AbstractInsnNode metaTracker = findLastCall(
            init, "zombie/iso/MetaTracker", "load", "()V"
        );
        if (metaTracker != null) {
            insertMarkAfter(init, metaTracker, "metaTracker");
            any = true;
        }

        AbstractInsnNode start = null;
        for (AbstractInsnNode insn : init.instructions.toArray()) {
            if (insn instanceof LdcInsnNode ldc
                && "WorldStreamer.isBusy() loop end".equals(ldc.cst)) {
                AbstractInsnNode next = insn.getNext();
                while (next != null && !(next instanceof MethodInsnNode)) {
                    next = next.getNext();
                }
                start = next;
            }
        }

        if (start != null) {
            insertMarkAfter(init, start, "worldStreamerLoop");
            any = true;
        }

        AbstractInsnNode loadPlayer = findLastCall(
            init, "zombie/iso/IsoCell", "LoadPlayer", "(I)Z"
        );
        if (loadPlayer != null) {
            // Split the chunk-copy loop from the player read: both currently
            // sit in one 1.5s block after WorldStreamer.
            insertMarkBefore(init, loadPlayer, "chunkApply");
            insertMarkAfter(init, loadPlayer, "loadPlayer");
            any = true;
        }

        AbstractInsnNode reanimated = findLastCall(
            init, "zombie/ReanimatedPlayers", "loadReanimatedPlayers", "()V"
        );
        if (reanimated != null) {
            // The player block differs by branch: an existing save calls
            // LoadPlayer, a new game constructs the player and fires OnNewGame.
            // Marking right before the reanimated call captures the whole block
            // under one label instead of letting it fall into `reanimated`.
            insertMarkBefore(init, reanimated, "player");
            insertMarkAfter(init, reanimated, "reanimated");
            any = true;
        }

        return any;
    }

    private record MarkRule(String phase, String owner, String name, String desc) {}

    /**
     * Starts MapCollisionData.init on a worker right after CreateStep2 and
     * turns the stock init call into a join. The two values already on the
     * stack (instance, metaGrid) are passed through so inline mode is a
     * drop-in fallback.
     */
    private static boolean patchAsyncCollision(ClassNode node) {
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
                && "io/pzcore/PzCoreCollisionInit".equals(call.owner)) {
                return false;
            }
        }

        AbstractInsnNode createStep2 = findLastCall(
            init, "zombie/iso/IsoMetaGrid", "CreateStep2", "()V"
        );
        AbstractInsnNode initCall = findLastCall(
            init, "zombie/MapCollisionData", "init", "(Lzombie/iso/IsoMetaGrid;)V"
        );

        if (createStep2 == null || !(initCall instanceof MethodInsnNode call)) {
            return false;
        }

        InsnList startCode = new InsnList();
        startCode.add(new VarInsnNode(Opcodes.ALOAD, 0));
        startCode.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreCollisionInit",
            "start",
            "(Ljava/lang/Object;)V",
            false
        ));
        init.instructions.insert(createStep2, startCode);

        call.setOpcode(Opcodes.INVOKESTATIC);
        call.owner = "io/pzcore/PzCoreCollisionInit";
        call.name = "awaitInit";
        call.desc = "(Ljava/lang/Object;Ljava/lang/Object;)V";
        call.itf = false;
        return true;
    }

    private static AbstractInsnNode findLastCall(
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

    private static AbstractInsnNode findEventTrigger(MethodNode method, String event) {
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

    private static void insertMarkAfter(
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
