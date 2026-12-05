package io.pzcore.patch;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import io.pzcore.*;
import static io.pzcore.patch.PatchSupport.*;


public final class StartupPatcher {
    @PzPatch(
        id = "gameLoading",
        targets = {
            "zombie/gameStates/GameLoadingState",
            "zombie/gameStates/GameLoadingState$1"
        },
        description = "Load profile markers"
    )
    public static byte[] patchGameLoading(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patchedReset = false;
            boolean patchedFinish = false;
            boolean patchedAssetWait = false;
            boolean patchedPost = false;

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
            patchedAssetWait = patchAssetWait(node);
            patchedPost = patchPostLoading(node);

            if (!patchedReset && !patchedFinish && !patchedAssetWait
                && !patchedPost) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);

            PzCoreLog.info(
                "patched GameLoadingState profile: beginLoad=" + patchedReset
                    + " sendDone=" + patchedFinish
                    + " assetWait=" + patchedAssetWait
                    + " postTail=" + patchedPost
            );
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("GameLoadingState profile patch failed: " + t);
            return null;
        }
    }

    /**
     * Times the asset barrier. The loading thread waits here until
     * ModelManager has finished animations and the file system queue is empty;
     * this was the hidden ~8 s tail of the first load.
     */
    private static boolean patchAssetWait(ClassNode node) {
        for (MethodNode method : node.methods) {
            AbstractInsnNode start = findPrintln(
                method, "bWaitForAssetLoadingToFinish2 start"
            );
            AbstractInsnNode end = findPrintln(
                method, "bWaitForAssetLoadingToFinish2 end"
            );
            if (start == null || end == null) {
                continue;
            }

            boolean already = false;
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn instanceof LdcInsnNode ldc
                    && "assetWait".equals(ldc.cst)) {
                    already = true;
                    break;
                }
            }
            if (!already) {
                insertMarkAfter(method, start, "assetWaitStart");
                insertMarkAfter(method, end, "assetWait");
            }
            return true;
        }
        return false;
    }

    /**
     * Times the post-sendDone wait: world streaming, model animations, the
     * click-to-skip prompt and the state exit. Those are outside the loader's
     * own phases and were the hidden first-load tail.
     */
    private static boolean patchPostLoading(ClassNode node) {
        boolean any = false;
        for (MethodNode method : node.methods) {
            if ("update".equals(method.name)
                && "()Lzombie/gameStates/GameStateMachine$StateAction;"
                    .equals(method.desc)) {
                if (!hasProfilerCall(method, "postTick")) {
                    prependStaticCall(method, "postTick");
                    any = true;
                }
            } else if ("exit".equals(method.name) && "()V".equals(method.desc)) {
                if (!hasProfilerCall(method, "postExit")) {
                    prependStaticCall(method, "postExit");
                    any = true;
                }
            }
        }
        return any;
    }

    private static boolean hasProfilerCall(MethodNode method, String name) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreLoadProfiler".equals(call.owner)
                && name.equals(call.name)) {
                return true;
            }
        }
        return false;
    }

    private static AbstractInsnNode findPrintln(MethodNode method, String text) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (!(insn instanceof LdcInsnNode ldc)
                || !text.equals(ldc.cst)) {
                continue;
            }
            AbstractInsnNode next = insn.getNext();
            while (next != null && !(next instanceof MethodInsnNode)) {
                next = next.getNext();
            }
            if (next instanceof MethodInsnNode call
                && "println".equals(call.name)) {
                return call;
            }
        }
        return null;
    }

    /**
     * Attributes the silent tail of LoadPlayer: the stock map_p.bin path is
     * fast, but a missing map_p.bin runs importPlayersFromVehiclesDB() and
     * loadLocalPlayer(), which can block for many seconds. Phase marks split
     * those calls and the IsoPlayer byte load on the file path.
     */
    @PzPatch(
        id = "isoCell",
        targets = "zombie/iso/IsoCell",
        early = true,
        description = "Player load timing"
    )
    public static byte[] patchIsoCell(byte[] classfileBuffer) {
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

    public static void insertCallMark(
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

    @PzPatch(
        id = "startupIdle",
        targets = {
            "zombie/gameStates/TISLogoState",
            "zombie/gameStates/MainScreenState"
        },
        description = "Idle prefetch and menu warm-up"
    )
    public static byte[] patchStartupIdle(byte[] classfileBuffer) {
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

            boolean hasPrefetch = false;
            boolean hasPreload = false;
            boolean hasWarm = false;
            boolean hasTilePreread = false;
            boolean hasClassWarm = false;
            for (AbstractInsnNode insn : enter.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreAgent".equals(call.owner)
                    && "startLoadPrefetch".equals(call.name)) {
                    hasPrefetch = true;
                }
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreMetaCache".equals(call.owner)
                    && "preloadAsync".equals(call.name)) {
                    hasPreload = true;
                }
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreAnimationWarm".equals(call.owner)
                    && "warmAsync".equals(call.name)) {
                    hasWarm = true;
                }
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreTileCache".equals(call.owner)
                    && "prereadAsync".equals(call.name)) {
                    hasTilePreread = true;
                }
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreClassWarm".equals(call.owner)
                    && "warmAsync".equals(call.name)) {
                    hasClassWarm = true;
                }
            }
            if (hasPrefetch && hasPreload && hasWarm
                && hasTilePreread && hasClassWarm) {
                return null;
            }

            InsnList code = new InsnList();
            if (!hasClassWarm) {
                code.add(new MethodInsnNode(
                    Opcodes.INVOKESTATIC,
                    "io/pzcore/PzCoreClassWarm",
                    "warmAsync",
                    "()V",
                    false
                ));
            }
            if (!hasTilePreread) {
                code.add(new MethodInsnNode(
                    Opcodes.INVOKESTATIC,
                    "io/pzcore/PzCoreTileCache",
                    "prereadAsync",
                    "()V",
                    false
                ));
            }
            if (!hasWarm) {
                code.add(new MethodInsnNode(
                    Opcodes.INVOKESTATIC,
                    "io/pzcore/PzCoreAnimationWarm",
                    "warmAsync",
                    "()V",
                    false
                ));
            }
            if (!hasPreload) {
                code.add(new MethodInsnNode(
                    Opcodes.INVOKESTATIC,
                    "io/pzcore/PzCoreMetaCache",
                    "preloadAsync",
                    "()V",
                    false
                ));
            }
            if (!hasPrefetch) {
                code.add(new MethodInsnNode(
                    Opcodes.INVOKESTATIC,
                    "io/pzcore/PzCoreAgent",
                    "startLoadPrefetch",
                    "()V",
                    false
                ));
            }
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

    @PzPatch(
        id = "menuLuaWarm",
        targets = "zombie/gameStates/MainScreenState",
        description = "Warm the Lua interpreter while the menu is up"
    )
    public static byte[] patchMenuLuaWarm(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode update = null;
            for (MethodNode method : node.methods) {
                if ("update".equals(method.name)) {
                    update = method;
                    break;
                }
            }
            if (update == null) {
                return null;
            }

            for (AbstractInsnNode insn : update.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreLuaWarm".equals(call.owner)
                    && "tick".equals(call.name)) {
                    return null;
                }
            }

            update.instructions.insert(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreLuaWarm",
                "tick",
                "()V",
                false
            ));

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched MainScreenState: lua warm");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("menu lua warm patch failed: " + t);
            return null;
        }
    }

    @PzPatch(
        id = "menuWorldPreload",
        targets = "zombie/gameStates/MainScreenState",
        description = "Run the world preload probe from the menu idle loop"
    )
    public static byte[] patchMenuWorldPreload(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode update = null;
            for (MethodNode method : node.methods) {
                if ("update".equals(method.name)) {
                    update = method;
                    break;
                }
            }
            if (update == null) {
                return null;
            }

            for (AbstractInsnNode insn : update.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreWorldPreload".equals(call.owner)
                    && "tick".equals(call.name)) {
                    return null;
                }
            }

            LabelNode body = new LabelNode();
            InsnList code = new InsnList();
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreWorldPreload",
                "tick",
                "()V",
                false
            ));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreWorldPreload",
                "shouldBlockMenu",
                "()Z",
                false
            ));
            code.add(new JumpInsnNode(Opcodes.IFEQ, body));
            code.add(new FieldInsnNode(
                Opcodes.GETSTATIC,
                "zombie/gameStates/GameStateMachine$StateAction",
                "Remain",
                "Lzombie/gameStates/GameStateMachine$StateAction;"
            ));
            code.add(new InsnNode(Opcodes.ARETURN));
            code.add(body);
            code.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
            update.instructions.insert(code);

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched MainScreenState: world preload");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("menu world preload patch failed: " + t);
            return null;
        }
    }

    @PzPatch(
        id = "preloadLuaEvents",
        targets = "zombie/Lua/LuaEventManager",
        description = "Hold queued Lua events while a preload loader owns Lua"
    )
    public static byte[] patchPreloadLuaEvents(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode method = null;
            for (MethodNode candidate : node.methods) {
                if ("RunQueuedEvents".equals(candidate.name)
                    && "()V".equals(candidate.desc)) {
                    method = candidate;
                    break;
                }
            }
            if (method == null) {
                return null;
            }

            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreWorldPreload".equals(call.owner)
                    && "loaderAlive".equals(call.name)) {
                    return null;
                }
            }

            LabelNode body = new LabelNode();
            InsnList code = new InsnList();
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreWorldPreload",
                "loaderAlive",
                "()Z",
                false
            ));
            code.add(new JumpInsnNode(Opcodes.IFEQ, body));
            code.add(new InsnNode(Opcodes.RETURN));
            code.add(body);
            code.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
            method.instructions.insert(code);

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched LuaEventManager: preload event hold");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("preload event hold patch failed: " + t);
            return null;
        }
    }

    @PzPatch(
        id = "loadingAdopt",
        targets = "zombie/gameStates/LoadingQueueState",
        description = "Adopt a preloaded world instead of starting a new load"
    )
    public static byte[] patchLoadingAdopt(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode redirect = null;
            for (MethodNode method : node.methods) {
                if ("redirectState".equals(method.name)
                    && "()Lzombie/gameStates/GameState;".equals(method.desc)) {
                    redirect = method;
                    break;
                }
            }
            if (redirect == null) {
                return null;
            }

            redirect.instructions.clear();
            redirect.tryCatchBlocks.clear();
            redirect.localVariables = null;
            redirect.visibleLocalVariableAnnotations = null;
            redirect.invisibleLocalVariableAnnotations = null;

            LabelNode stock = new LabelNode();
            LabelNode fresh = new LabelNode();
            InsnList code = new InsnList();
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreWorldPreload",
                "adopt",
                "()Ljava/lang/Object;",
                false
            ));
            code.add(new TypeInsnNode(
                Opcodes.CHECKCAST, "zombie/gameStates/GameLoadingState"
            ));
            code.add(new VarInsnNode(Opcodes.ASTORE, 1));
            code.add(new VarInsnNode(Opcodes.ALOAD, 1));
            code.add(new JumpInsnNode(Opcodes.IFNULL, stock));
            code.add(new VarInsnNode(Opcodes.ALOAD, 1));
            code.add(new InsnNode(Opcodes.ARETURN));
            code.add(stock);
            code.add(new FrameNode(
                Opcodes.F_APPEND, 1,
                new Object[]{"zombie/gameStates/GameLoadingState"}, 0, null
            ));
            code.add(new FieldInsnNode(
                Opcodes.GETSTATIC,
                "zombie/gameStates/LoadingQueueState",
                "cancel",
                "Z"
            ));
            code.add(new JumpInsnNode(Opcodes.IFEQ, fresh));
            code.add(new TypeInsnNode(
                Opcodes.NEW, "zombie/gameStates/MainScreenState"
            ));
            code.add(new InsnNode(Opcodes.DUP));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESPECIAL,
                "zombie/gameStates/MainScreenState",
                "<init>",
                "()V",
                false
            ));
            code.add(new InsnNode(Opcodes.ARETURN));
            code.add(fresh);
            code.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
            code.add(new TypeInsnNode(
                Opcodes.NEW, "zombie/gameStates/GameLoadingState"
            ));
            code.add(new InsnNode(Opcodes.DUP));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESPECIAL,
                "zombie/gameStates/GameLoadingState",
                "<init>",
                "()V",
                false
            ));
            code.add(new InsnNode(Opcodes.ARETURN));
            redirect.instructions.add(code);

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched LoadingQueueState: world adopt");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("loading adopt patch failed: " + t);
            return null;
        }
    }

    @PzPatch(
        id = "gameLoadingAdopt",
        targets = "zombie/gameStates/GameLoadingState",
        description = "Skip enter() when the state was preloaded"
    )
    public static byte[] patchGameLoadingAdopt(byte[] classfileBuffer) {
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
                    && "io/pzcore/PzCoreWorldPreload".equals(call.owner)
                    && "skipEnter".equals(call.name)) {
                    return null;
                }
            }

            LabelNode body = new LabelNode();
            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreWorldPreload",
                "skipEnter",
                "(Ljava/lang/Object;)Z",
                false
            ));
            code.add(new JumpInsnNode(Opcodes.IFEQ, body));
            code.add(new InsnNode(Opcodes.RETURN));
            code.add(body);
            code.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
            enter.instructions.insert(code);

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched GameLoadingState: adopt skip");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("game loading adopt patch failed: " + t);
            return null;
        }
    }

    @PzPatch(
        id = "loaderOwnership",
        targets = "zombie/gameStates/GameLoadingState$1",
        description = "Let the menu keep using Lua while a preload loader runs"
    )
    public static byte[] patchLoaderOwnership(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode run = null;
            for (MethodNode method : node.methods) {
                if ("run".equals(method.name) && "()V".equals(method.desc)) {
                    run = method;
                    break;
                }
            }
            if (run == null) {
                return null;
            }

            for (AbstractInsnNode insn : run.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreWorldPreload".equals(call.owner)
                    && "afterOwnerSet".equals(call.name)) {
                    return null;
                }
            }

            AbstractInsnNode anchor = null;
            int ownerFields = 0;
            for (AbstractInsnNode insn : run.instructions.toArray()) {
                if (insn instanceof FieldInsnNode field
                    && "debugOwnerThread".equals(field.name)) {
                    ownerFields++;
                    if (ownerFields == 2) {
                        anchor = insn;
                        break;
                    }
                }
            }
            if (anchor == null) {
                PzCoreLog.warn("loader ownership: owner write not found");
                return null;
            }

            run.instructions.insert(anchor, new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreWorldPreload",
                "afterOwnerSet",
                "()V",
                false
            ));

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched GameLoadingState$1: loader ownership");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("loader ownership patch failed: " + t);
            return null;
        }
    }

    @PzPatch(
        id = "playerDb",
        targets = "zombie/savefile/PlayerDB",
        early = true,
        description = "Player construction timing"
    )
    public static byte[] patchPlayerDb(byte[] classfileBuffer) {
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

            local.instructions.insert(markInsns("playerLoadStart"));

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

}
