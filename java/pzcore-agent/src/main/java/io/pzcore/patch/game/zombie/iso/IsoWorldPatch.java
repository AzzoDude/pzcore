package io.pzcore.patch.game.zombie.iso;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Target: {@code zombie/iso/IsoWorld}.
 *
 * <p>Port of the former {@code WorldPatcher} ({@code @PzPatch(id = "world")}).
 * Keeps the same load-phase marks, item-picker offload, async collision
 * startup, meta-grid retransform hook, tile-definition skip guard and vehicle
 * zone short circuit.
 */
@PatchTarget(target = "zombie/iso/IsoWorld", early = true)
public final class IsoWorldPatch extends ClassPatch {
    private static final String TARGET = "zombie/iso/IsoWorld";
    private static final String INIT = "init";
    private static final String VOID = "()V";
    private static final String TILE_DEFS_DESC =
        "(Lzombie/iso/sprite/IsoSpriteManager;Ljava/lang/String;I)V";
    private static final String VEHICLES = "checkVehiclesZones";

    public IsoWorldPatch() {
        super(List.of(new WorldStep()));
    }

    private static final class WorldStep implements PatchStep {
        @Override
        public String id() {
            return "world";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            List<MethodPatch> patches = new ArrayList<>();

            MethodModel tileDefs = ClassfileSupport.method(
                model, "LoadTileDefinitionsPropertyStrings", TILE_DEFS_DESC
            );
            if (tileDefs != null
                && !ClassfileSupport.hasCall(
                    tileDefs, "io/pzcore/cache/PzCoreTileCache", "shouldSkipPropertyFile"
                )) {
                patches.add(new MethodPatch(
                    "LoadTileDefinitionsPropertyStrings",
                    TILE_DEFS_DESC,
                    tileDefinitionGuard()
                ));
            }

            MethodModel tileDefsBin = ClassfileSupport.method(
                model, "LoadTileDefinitions", TILE_DEFS_DESC
            );
            if (tileDefsBin != null
                && !ClassfileSupport.hasCall(
                    tileDefsBin, "io/pzcore/cache/PzCoreTileCache", "shouldSkipTileDefinitions"
                )) {
                patches.add(new MethodPatch(
                    "LoadTileDefinitions",
                    TILE_DEFS_DESC,
                    tileDefinitionsGuard()
                ));
            }

            MethodModel init = ClassfileSupport.method(model, INIT, VOID);
            if (init != null) {
                CodeTransform code = null;
                code = ClassfileSupport.chain(code, itemPicker(init));
                code = ClassfileSupport.chain(code, phaseTiming(init));
                code = ClassfileSupport.chain(code, asyncCollision(init));
                code = ClassfileSupport.chain(code, metaGridRetransform(init));
                if (!ClassfileSupport.hasCall(init, "io/pzcore/hook/PzCoreHooks", "worldStreamerBusy")) {
                    code = ClassfileSupport.chain(code, worldStreamerSkip());
                }
                if (code != null) {
                    patches.add(new MethodPatch(INIT, VOID, code));
                }
            }

            MethodModel vehicles = ClassfileSupport.method(model, VEHICLES, VOID);
            if (vehicles != null
                && !ClassfileSupport.hasCall(
                    vehicles, "io/pzcore/hook/PzCoreGameHooks",
                    "shouldSkipVehicleZoneCheck"
                )) {
                patches.add(new MethodPatch(
                    VEHICLES, VOID, vehicleZoneGuard()
                ));
            }

            if (patches.isEmpty()) {
                return null;
            }

            return new ClassTransform() {
                @Override
                public void accept(ClassBuilder builder, ClassElement element) {
                    if (element instanceof MethodModel method) {
                        for (MethodPatch patch : patches) {
                            if (patch.matches(method)) {
                                builder.transformMethod(
                                    method,
                                    MethodTransform.transformingCode(
                                        patch.code()
                                    )
                                );
                                return;
                            }
                        }
                    }
                    builder.with(element);
                }
            };
        }
    }

    /**
     * One method body to rewrite. The patches are dispatched from a single
     * class transform: chaining per-method transforms with
     * {@code ClassTransform.andThen} intersects their method filters, so
     * disjoint targets would cancel each other out.
     */
    private record MethodPatch(String name, String desc, CodeTransform code) {
        boolean matches(MethodModel method) {
            return name.equals(method.methodName().stringValue())
                && desc.equals(
                    method.methodTypeSymbol().descriptorString()
                );
        }
    }


    // ---------------------------------------------------------------- tile

    /**
     * Early return when the base tile property file is served from the cache.
     * The stock parser keeps running for mod files, which never satisfy the
     * cache's base-file whitelist.
     */
    private static CodeTransform tileDefinitionGuard() {
        return ClassfileSupport.prepend(builder -> {
            Label proceed = builder.newLabel();
            builder.aload(2);
            ClassfileSupport.staticCall(
                builder, "io/pzcore/cache/PzCoreTileCache",
                "shouldSkipPropertyFile", "(Ljava/lang/String;)Z"
            );
            builder.ifeq(proceed);
            builder.return_();
            builder.labelBinding(proceed);
        });
    }

    /** Risky opt-in: skip the WorldStreamer.isBusy() wait during load. */
    private static CodeTransform worldStreamerSkip() {
        return ClassfileSupport.replaceCall(
            e -> e instanceof InvokeInstruction call
                && "zombie/iso/WorldStreamer".equals(call.owner().asInternalName())
                && "isBusy".equals(call.name().stringValue())
                && "()Z".equals(call.typeSymbol().descriptorString()),
            builder -> ClassfileSupport.staticCall(
                builder, "io/pzcore/hook/PzCoreHooks", "worldStreamerBusy", "()Z"
            )
        );
    }

    private static CodeTransform tileDefinitionsGuard() {
        return ClassfileSupport.prepend(builder -> {
            Label proceed = builder.newLabel();
            builder.aload(2);
            ClassfileSupport.staticCall(
                builder, "io/pzcore/cache/PzCoreTileCache",
                "shouldSkipTileDefinitions", "(Ljava/lang/String;)Z"
            );
            builder.ifeq(proceed);
            builder.return_();
            builder.labelBinding(proceed);
        });
    }

    // ---------------------------------------------------------- item picker

    private static CodeTransform itemPicker(MethodModel method) {
        List<CodeElement> elements = ClassfileSupport.elements(method);

        Predicate<CodeElement> parse = call(
            "zombie/inventory/ItemPickerJava", "Parse", VOID
        );
        Predicate<CodeElement> toLua = call(
            "zombie/ZomboidGlobals", "toLua", VOID
        );
        Predicate<CodeElement> await = constant("OnLoadedTileDefinitions");

        int parseAt = lastIndex(elements, parse);
        int toLuaAt = lastIndex(elements, toLua);
        int awaitAt = lastIndex(elements, await);
        if (parseAt < 0 || toLuaAt < 0 || awaitAt < 0) {
            return null;
        }
        if (awaitAt < toLuaAt || parseAt > toLuaAt) {
            return null;
        }

        CodeTransform code = dropOccurrence(
            parse, occurrenceCount(elements, parse)
        );
        code = code.andThen(afterOccurrence(
            toLua,
            occurrenceCount(elements, toLua),
            builder -> ClassfileSupport.staticCall(
                builder, "io/pzcore/hook/PzCoreLoadProfiler",
                "startItemPickerParse", VOID
            )
        ));
        code = code.andThen(beforeOccurrence(
            await,
            occurrenceCount(elements, await),
            builder -> ClassfileSupport.staticCall(
                builder, "io/pzcore/hook/PzCoreLoadProfiler",
                "awaitItemPickerParse", VOID
            )
        ));
        return code;
    }

    // -------------------------------------------------------- phase timing

    private record MarkRule(String phase, String owner, String name, String desc) {}

    private static final MarkRule[] MARK_RULES = {
        new MarkRule("metaScan", "zombie/iso/IsoMetaGrid", "CreateStep1", VOID),
        new MarkRule("tileProps", TARGET, "LoadTileDefinitionsPropertyStrings", TILE_DEFS_DESC),
        new MarkRule("tileModProps", "zombie/ZomboidFileSystem", "loadModTileDefPropertyStrings", VOID),
        new MarkRule("tileCustomProps", TARGET, "SetCustomPropertyValues", VOID),
        new MarkRule("tileLookup", TARGET, "GenerateTilePropertyLookupTables", VOID),
        new MarkRule("tileBinary", TARGET, "LoadTileDefinitions", TILE_DEFS_DESC),
        new MarkRule("tileModDefs", "zombie/ZomboidFileSystem", "loadModTileDefs", VOID),
        new MarkRule("metaWait", "zombie/iso/IsoMetaGrid", "CreateStep2", VOID),
        new MarkRule("metaLoad", "zombie/iso/IsoMetaGrid", "load", VOID),
        new MarkRule("metaCells", "zombie/iso/IsoMetaGrid", "loadCells",
            "(Ljava/lang/String;Ljava/lang/String;Lzombie/util/lambda/QuadConsumer;)V"),
        new MarkRule("zoneFiles", "zombie/iso/IsoMetaGrid", "processZones", VOID),
        new MarkRule("itemConfig", "zombie/inventory/ItemConfigurator", "Preprocess", VOID),
        new MarkRule("mapCollision", "zombie/MapCollisionData", "init",
            "(Lzombie/iso/IsoMetaGrid;)V"),
        new MarkRule("worldStreamerCreate", "zombie/iso/WorldStreamer", "create", VOID),
        new MarkRule("chunkMap", "zombie/iso/IsoChunkMap", "calculateZExtentsForChunkMap", VOID),
        new MarkRule("recipes", null, "VerifyAllCraftRecipesAreLearnable", null),
        new MarkRule("survivors", null, "PopulateCellWithSurvivors", null),
        new MarkRule("worldDict", null, "onWorldLoaded", null),
        new MarkRule("weather", null, "initWeatherFx", null),
    };

    private static CodeTransform phaseTiming(MethodModel method) {
        List<CodeElement> elements = ClassfileSupport.elements(method);

        for (CodeElement element : elements) {
            if (element instanceof InvokeInstruction call
                && "io/pzcore/hook/PzCoreLoadProfiler".equals(
                    call.owner().asInternalName()
                )
                && ("startPhaseTiming".equals(call.name().stringValue())
                    || "mark".equals(call.name().stringValue()))) {
                return null;
            }
        }

        CodeTransform code = null;
        boolean any = false;

        for (MarkRule rule : MARK_RULES) {
            Predicate<CodeElement> match = call(rule.owner(), rule.name(), rule.desc());
            int occurrence = occurrenceCount(elements, match);
            if (occurrence > 0) {
                code = ClassfileSupport.chain(code, afterOccurrence(
                    match, occurrence,
                    builder -> ClassfileSupport.mark(builder, rule.phase())
                ));
                any = true;
            }
        }

        CodeElement mapZonesLua = findEventTrigger(elements, "OnLoadMapZones");
        if (mapZonesLua != null) {
            code = ClassfileSupport.chain(code, afterCall(
                elements, mapZonesLua,
                builder -> ClassfileSupport.mark(builder, "mapZonesLua")
            ));
            any = true;
        }

        CodeElement loadedMapZones = findEventTrigger(elements, "OnLoadedMapZones");
        if (loadedMapZones != null) {
            code = ClassfileSupport.chain(code, afterCall(
                elements, loadedMapZones,
                builder -> ClassfileSupport.mark(builder, "mapZonesDone")
            ));
            any = true;
        }

        Predicate<CodeElement> lighting = call(
            "zombie/iso/LightingThread", "create", VOID
        );
        int lightingAt = lastIndex(elements, lighting);
        if (lightingAt >= 0) {
            code = ClassfileSupport.chain(code, afterOccurrence(
                lighting, occurrenceCount(elements, lighting),
                builder -> ClassfileSupport.mark(builder, "lighting")
            ));
            any = true;
        }

        Predicate<CodeElement> metaTracker = call(
            "zombie/iso/MetaTracker", "load", VOID
        );
        int metaTrackerAt = lastIndex(elements, metaTracker);
        if (metaTrackerAt >= 0) {
            code = ClassfileSupport.chain(code, afterOccurrence(
                metaTracker, occurrenceCount(elements, metaTracker),
                builder -> ClassfileSupport.mark(builder, "metaTracker")
            ));
            any = true;
        }

        CodeElement worldStreamerLoop = findWorldStreamerLoopEnd(elements);
        if (worldStreamerLoop != null) {
            code = ClassfileSupport.chain(code, afterCall(
                elements, worldStreamerLoop,
                builder -> ClassfileSupport.mark(builder, "worldStreamerLoop")
            ));
            any = true;
        }

        Predicate<CodeElement> loadPlayer = call(
            "zombie/iso/IsoCell", "LoadPlayer", "(I)Z"
        );
        int loadPlayerAt = lastIndex(elements, loadPlayer);
        if (loadPlayerAt >= 0) {
            int occurrence = occurrenceCount(elements, loadPlayer);
            code = ClassfileSupport.chain(code, beforeOccurrence(
                loadPlayer, occurrence,
                builder -> ClassfileSupport.mark(builder, "chunkApply")
            ));
            code = ClassfileSupport.chain(code, afterOccurrence(
                loadPlayer, occurrence,
                builder -> ClassfileSupport.mark(builder, "loadPlayer")
            ));
            any = true;
        }

        Predicate<CodeElement> reanimated = call(
            "zombie/ReanimatedPlayers", "loadReanimatedPlayers", VOID
        );
        int reanimatedAt = lastIndex(elements, reanimated);
        if (reanimatedAt >= 0) {
            int occurrence = occurrenceCount(elements, reanimated);
            code = ClassfileSupport.chain(code, beforeOccurrence(
                reanimated, occurrence,
                builder -> ClassfileSupport.mark(builder, "player")
            ));
            code = ClassfileSupport.chain(code, afterOccurrence(
                reanimated, occurrence,
                builder -> ClassfileSupport.mark(builder, "reanimated")
            ));
            any = true;
        }

        return any ? code : null;
    }

    private static CodeElement findEventTrigger(
        List<CodeElement> elements, String event
    ) {
        for (int i = 0; i < elements.size(); i++) {
            if (!(elements.get(i) instanceof ConstantInstruction ldc)
                || !event.equals(ldc.constantValue())) {
                continue;
            }
            CodeElement next = nextCall(elements, i);
            if (next instanceof InvokeInstruction call
                && "zombie/Lua/LuaEventManager".equals(
                    call.owner().asInternalName()
                )
                && "triggerEvent".equals(call.name().stringValue())) {
                return call;
            }
        }
        return null;
    }

    private static CodeElement findWorldStreamerLoopEnd(List<CodeElement> elements) {
        CodeElement found = null;
        for (int i = 0; i < elements.size(); i++) {
            if (elements.get(i) instanceof ConstantInstruction ldc
                && "WorldStreamer.isBusy() loop end".equals(
                    ldc.constantValue()
                )) {
                found = nextCall(elements, i);
            }
        }
        return found;
    }

    private static CodeElement nextCall(List<CodeElement> elements, int from) {
        for (int i = from + 1; i < elements.size(); i++) {
            if (elements.get(i) instanceof InvokeInstruction) {
                return elements.get(i);
            }
        }
        return null;
    }

    // ---------------------------------------------------------- collision

    private static CodeTransform asyncCollision(MethodModel method) {
        List<CodeElement> elements = ClassfileSupport.elements(method);

        if (hasOwnerCall(elements, "io/pzcore/hook/PzCoreCollisionInit")) {
            return null;
        }

        Predicate<CodeElement> createStep2 = call(
            "zombie/iso/IsoMetaGrid", "CreateStep2", VOID
        );
        Predicate<CodeElement> initCall = call(
            "zombie/MapCollisionData", "init", "(Lzombie/iso/IsoMetaGrid;)V"
        );

        int createOccurrence = occurrenceCount(elements, createStep2);
        int initOccurrence = occurrenceCount(elements, initCall);
        if (createOccurrence == 0 || initOccurrence == 0) {
            return null;
        }

        CodeTransform code = afterOccurrence(
            createStep2, createOccurrence,
            builder -> {
                builder.aload(0);
                ClassfileSupport.staticCall(
                    builder, "io/pzcore/hook/PzCoreCollisionInit",
                    "start", "(Ljava/lang/Object;)V"
                );
            }
        );
        code = code.andThen(replaceOccurrence(
            initCall, initOccurrence,
            builder -> ClassfileSupport.staticCall(
                builder, "io/pzcore/hook/PzCoreCollisionInit",
                "awaitInit", "(Ljava/lang/Object;Ljava/lang/Object;)V"
            )
        ));
        return code;
    }

    // ----------------------------------------------------------- meta grid

    private static CodeTransform metaGridRetransform(MethodModel method) {
        if (ClassfileSupport.hasCall(
            method, "io/pzcore/agent/PzCoreAgent", "retransformMetaGrid"
        )) {
            return null;
        }

        List<CodeElement> elements = ClassfileSupport.elements(method);
        Predicate<CodeElement> createStep1 = call(
            "zombie/iso/IsoMetaGrid", "CreateStep1", VOID
        );
        int total = occurrenceCount(elements, createStep1);
        if (total == 0) {
            return null;
        }

        int callAt = lastIndex(elements, createStep1);
        int fieldAt = previousInstruction(elements, callAt);
        int loadAt = fieldAt < 0 ? -1 : previousInstruction(elements, fieldAt);
        if (loadAt < 0
            || fieldAt < 0
            || !isMetaGridGetfield(elements.get(fieldAt))
            || !isAloadZero(elements.get(loadAt))) {
            return null;
        }

        return retransformBeforeCreateStep1(total);
    }

    /**
     * Emits the retransform call immediately before the {@code aload 0} that
     * feeds {@code getfield metaGrid} for the last {@code CreateStep1} call.
     * Two instructions are held back so the aload is still available when the
     * anchor call is recognised.
     */
    private static CodeTransform retransformBeforeCreateStep1(int target) {
        return new CodeTransform() {
            private final List<CodeElement> buffer = new ArrayList<>();
            private int seen;
            private boolean decided;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                buffer.add(element);
                if (!decided
                    && element instanceof InvokeInstruction call
                    && isCreateStep1(call)) {
                    seen++;
                    if (seen == target) {
                        decided = true;
                        insertBeforePattern(builder);
                    }
                }
                while (realInstructions(buffer) > 3) {
                    builder.with(buffer.remove(0));
                }
            }

            private void insertBeforePattern(CodeBuilder builder) {
                int callAt = lastInstruction(buffer);
                int fieldAt = previousInstruction(buffer, callAt);
                int loadAt = fieldAt < 0 ? -1 : previousInstruction(buffer, fieldAt);
                if (loadAt < 0
                    || fieldAt < 0
                    || !isMetaGridGetfield(buffer.get(fieldAt))
                    || !isAloadZero(buffer.get(loadAt))) {
                    return;
                }
                for (int i = 0; i < loadAt; i++) {
                    builder.with(buffer.get(i));
                }
                buffer.subList(0, loadAt).clear();
                ClassfileSupport.staticCall(
                    builder, "io/pzcore/agent/PzCoreAgent",
                    "retransformMetaGrid", VOID
                );
            }

            @Override
            public void atEnd(CodeBuilder builder) {
                for (CodeElement element : buffer) {
                    builder.with(element);
                }
                buffer.clear();
            }
        };
    }

    // ------------------------------------------------------------ vehicles

    private static CodeTransform vehicleZoneGuard() {
        return new CodeTransform() {
            private Label skip;
            private boolean started;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (!started) {
                    started = true;
                    skip = builder.newLabel();
                    builder.aload(0);
                    builder.getfield(
                        ClassfileSupport.cd(TARGET),
                        "metaGrid",
                        ClassfileSupport.cd("zombie/iso/IsoMetaGrid")
                    );
                    ClassfileSupport.staticCall(
                        builder, "io/pzcore/hook/PzCoreGameHooks",
                        "shouldSkipVehicleZoneCheck", "(Ljava/lang/Object;)Z"
                    );
                    builder.ifne(skip);
                }
                builder.with(element);
            }

            @Override
            public void atEnd(CodeBuilder builder) {
                if (skip == null) {
                    skip = builder.newLabel();
                }
                builder.labelBinding(skip);
                builder.return_();
            }
        };
    }

    // ------------------------------------------------------------- helpers

    private static Predicate<CodeElement> call(
        String owner, String name, String desc
    ) {
        return element -> element instanceof InvokeInstruction call
            && name.equals(call.name().stringValue())
            && (owner == null
                || owner.equals(call.owner().asInternalName()))
            && (desc == null
                || desc.equals(call.typeSymbol().descriptorString()));
    }

    private static Predicate<CodeElement> constant(String value) {
        return element -> element instanceof ConstantInstruction ldc
            && value.equals(ldc.constantValue());
    }

    private static int occurrenceCount(
        List<CodeElement> elements, Predicate<CodeElement> match
    ) {
        int count = 0;
        for (CodeElement element : elements) {
            if (match.test(element)) {
                count++;
            }
        }
        return count;
    }

    private static int lastIndex(
        List<CodeElement> elements, Predicate<CodeElement> match
    ) {
        int found = -1;
        for (int i = 0; i < elements.size(); i++) {
            if (match.test(elements.get(i))) {
                found = i;
            }
        }
        return found;
    }

    private static int occurrenceThrough(
        List<CodeElement> elements,
        Predicate<CodeElement> match,
        CodeElement target
    ) {
        int count = 0;
        for (CodeElement element : elements) {
            if (match.test(element)) {
                count++;
                if (element == target) {
                    return count;
                }
            }
        }
        return 0;
    }

    private static Predicate<CodeElement> sameCall(InvokeInstruction target) {
        return element -> element instanceof InvokeInstruction call
            && call.opcode() == target.opcode()
            && call.owner().asInternalName().equals(
                target.owner().asInternalName()
            )
            && call.name().stringValue().equals(
                target.name().stringValue()
            )
            && call.typeSymbol().descriptorString().equals(
                target.typeSymbol().descriptorString()
            );
    }

    private static CodeTransform afterCall(
        List<CodeElement> elements,
        CodeElement target,
        Consumer<CodeBuilder> emit
    ) {
        if (!(target instanceof InvokeInstruction call)) {
            return null;
        }
        Predicate<CodeElement> match = sameCall(call);
        int occurrence = occurrenceThrough(elements, match, target);
        return occurrence == 0
            ? null
            : afterOccurrence(match, occurrence, emit);
    }

    private static CodeTransform afterOccurrence(
        Predicate<CodeElement> match,
        int occurrence,
        Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            private int seen;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                builder.with(element);
                if (match.test(element) && ++seen == occurrence) {
                    emit.accept(builder);
                }
            }
        };
    }

    private static CodeTransform beforeOccurrence(
        Predicate<CodeElement> match,
        int occurrence,
        Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            private int seen;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (match.test(element) && ++seen == occurrence) {
                    emit.accept(builder);
                }
                builder.with(element);
            }
        };
    }

    private static CodeTransform replaceOccurrence(
        Predicate<CodeElement> match,
        int occurrence,
        Consumer<CodeBuilder> emit
    ) {
        return new CodeTransform() {
            private int seen;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (match.test(element) && ++seen == occurrence) {
                    emit.accept(builder);
                } else {
                    builder.with(element);
                }
            }
        };
    }

    private static CodeTransform dropOccurrence(
        Predicate<CodeElement> match,
        int occurrence
    ) {
        return new CodeTransform() {
            private int seen;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (match.test(element) && ++seen == occurrence) {
                    return;
                }
                builder.with(element);
            }
        };
    }

    private static boolean hasOwnerCall(
        List<CodeElement> elements, String owner
    ) {
        for (CodeElement element : elements) {
            if (element instanceof InvokeInstruction call
                && owner.equals(call.owner().asInternalName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCreateStep1(CodeElement element) {
        return element instanceof InvokeInstruction call
            && "zombie/iso/IsoMetaGrid".equals(call.owner().asInternalName())
            && "CreateStep1".equals(call.name().stringValue())
            && VOID.equals(call.typeSymbol().descriptorString());
    }

    private static boolean isMetaGridGetfield(CodeElement element) {
        return element instanceof FieldInstruction field
            && field.opcode() == Opcode.GETFIELD
            && "metaGrid".equals(field.name().stringValue());
    }

    private static boolean isAloadZero(CodeElement element) {
        return element instanceof LoadInstruction load
            && load.typeKind() == TypeKind.REFERENCE
            && load.slot() == 0;
    }

    private static int previousInstruction(
        List<CodeElement> elements, int from
    ) {
        for (int i = from - 1; i >= 0; i--) {
            if (elements.get(i) instanceof Instruction) {
                return i;
            }
        }
        return -1;
    }

    private static int lastInstruction(List<CodeElement> elements) {
        for (int i = elements.size() - 1; i >= 0; i--) {
            if (elements.get(i) instanceof Instruction) {
                return i;
            }
        }
        return -1;
    }

    private static int realInstructions(List<CodeElement> elements) {
        int count = 0;
        for (CodeElement element : elements) {
            if (element instanceof Instruction) {
                count++;
            }
        }
        return count;
    }
}



