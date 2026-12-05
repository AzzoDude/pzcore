package io.pzcore.patch;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import io.pzcore.*;
import static io.pzcore.patch.PatchSupport.*;


public final class WorldPatcher {
    @PzPatch(
        id = "world",
        targets = "zombie/iso/IsoWorld",
        description = "World setup, phase timing, async work"
    )
    public static byte[] patchIsoWorld(byte[] classfileBuffer, boolean retransform) {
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

    public static boolean insertMetaGridRetransform(MethodNode method) {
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

    public static boolean hasVehicleZoneGuard(MethodNode method) {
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

    public static void insertVehicleZoneGuard(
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
    public static boolean patchItemPicker(ClassNode node) {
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
    public static boolean patchPhaseTiming(ClassNode node) {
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
    public static boolean patchAsyncCollision(ClassNode node) {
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

    public static boolean hasTileDefSkipGuard(MethodNode method) {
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
    public static void insertTileDefSkipGuard(MethodNode method) {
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

}
