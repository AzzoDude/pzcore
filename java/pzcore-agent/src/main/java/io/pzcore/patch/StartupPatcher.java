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

            if (!patchedReset && !patchedFinish && !patchedAssetWait) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);

            PzCoreLog.info(
                "patched GameLoadingState profile: beginLoad=" + patchedReset
                    + " sendDone=" + patchedFinish
                    + " assetWait=" + patchedAssetWait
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
