package io.pzcore.patch.game.zombie.gameStates;

import io.pzcore.agent.PzCoreLog;
import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import io.pzcore.patch.game.zombie.iso.IsoWorldPatch;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

/** Target: {@code zombie/gameStates/GameLoadingState$1}. */
@PatchTarget(target = "zombie/gameStates/GameLoadingState$1", early = true)
public final class GameLoadingStateInner1Patch extends ClassPatch {
    private static final String PRELOAD = "io/pzcore/hook/PzCoreWorldPreload";
    private static final String ASSET_START =
        "bWaitForAssetLoadingToFinish2 start";
    private static final String ASSET_END =
        "bWaitForAssetLoadingToFinish2 end";

    public GameLoadingStateInner1Patch() {
        super(List.of(new AssetWaitStep(), new OwnershipStep(), new WorldRetransformStep()));
    }

    @Override
    public List<Class<? extends ClassPatch>> requires() {
        // The loader retransforms IsoWorld right before init().
        return List.of(IsoWorldPatch.class);
    }


    private static boolean printsAfter(
        List<CodeElement> elements, String text
    ) {
        for (int i = 0; i < elements.size(); i++) {
            CodeElement candidate = elements.get(i);
            if (!(candidate instanceof ConstantInstruction constant)
                || !text.equals(constant.constantValue())) {
                continue;
            }
            for (int j = i + 1; j < elements.size(); j++) {
                CodeElement next = elements.get(j);
                if (next instanceof InvokeInstruction call) {
                    if ("println".equals(call.name().stringValue())) {
                        return true;
                    }
                    break;
                }
            }
        }
        return false;
    }

    /** Times the asset barrier in the loader runnable. */
    private static final class AssetWaitStep implements PatchStep {
        @Override
        public String id() {
            return "gameLoading";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            for (MethodModel method : model.methods()) {
                List<CodeElement> elements = ClassfileSupport.elements(method);
                if (!printsAfter(elements, ASSET_START)
                    || !printsAfter(elements, ASSET_END)) {
                    continue;
                }
                boolean already = false;
                for (CodeElement element : elements) {
                    if (element instanceof ConstantInstruction constant
                        && "assetWait".equals(constant.constantValue())) {
                        already = true;
                        break;
                    }
                }

                String name = method.methodName().stringValue();
                String desc = method.methodTypeSymbol().descriptorString();
                MethodTransform transform;
                if (already) {
                    transform = MethodTransform.transformingCode(
                        CodeTransform.ACCEPT_ALL
                    );
                } else {
                    transform = MethodTransform.transformingCode(
                        new CodeTransform() {
                            private boolean sawStart;
                            private boolean sawEnd;
                            private boolean startDone;
                            private boolean endDone;

                            @Override
                            public void accept(
                                CodeBuilder builder, CodeElement element
                            ) {
                                builder.with(element);
                                if (element
                                    instanceof ConstantInstruction constant) {
                                    Object value = constant.constantValue();
                                    if (ASSET_START.equals(value)) {
                                        sawStart = true;
                                    } else if (ASSET_END.equals(value)) {
                                        sawEnd = true;
                                    }
                                } else if (element
                                    instanceof InvokeInstruction call) {
                                    if ("println".equals(
                                        call.name().stringValue()
                                    )) {
                                        if (!startDone && sawStart) {
                                            startDone = true;
                                            ClassfileSupport.mark(
                                                builder, "assetWaitStart"
                                            );
                                        }
                                        if (!endDone && sawEnd) {
                                            endDone = true;
                                            ClassfileSupport.mark(
                                                builder, "assetWait"
                                            );
                                        }
                                    }
                                    sawStart = false;
                                    sawEnd = false;
                                }
                            }
                        }
                    );
                }
                return ClassfileSupport.routes(List.of(ClassfileSupport.Route.of(name, desc, transform)));
            }
            return null;
        }
    }

    /** Lets the menu keep using Lua while a preload loader runs. */
    private static final class OwnershipStep implements PatchStep {
        @Override
        public String id() {
            return "loaderOwnership";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel run = ClassfileSupport.method(model, "run", "()V");
            if (run == null
                || ClassfileSupport.hasCall(run, PRELOAD, "afterOwnerSet")) {
                return null;
            }

            int ownerFields = 0;
            for (CodeElement element : ClassfileSupport.elements(run)) {
                if (element instanceof FieldInstruction field
                    && "debugOwnerThread".equals(field.name().stringValue())) {
                    ownerFields++;
                }
            }
            if (ownerFields < 2) {
                PzCoreLog.warn("loader ownership: owner write not found");
                return null;
            }

            CodeTransform code = new CodeTransform() {
                private int seen;

                @Override
                public void accept(CodeBuilder builder, CodeElement element) {
                    builder.with(element);
                    if (element instanceof FieldInstruction field
                        && "debugOwnerThread".equals(
                            field.name().stringValue()
                        )) {
                        seen++;
                        if (seen == 2) {
                            ClassfileSupport.staticCall(
                                builder, PRELOAD, "afterOwnerSet", "()V"
                            );
                        }
                    }
                }
            };
            return ClassfileSupport.routes(List.of(ClassfileSupport.Route.of(
                "run", "()V", MethodTransform.transformingCode(code)
            )));
        }
    }

    /**
     * Retransforms IsoWorld right before {@code IsoWorld.init()} runs.
     *
     * <p>If IsoWorld was linked before the agent transformer was armed, the
     * load-time patch is skipped and the world would load without any hooks
     * (no meta cache, no tile cache, no load marks). Retransforming at the
     * last safe moment guarantees the hooks are live for this load.
     */
    private static final class WorldRetransformStep implements PatchStep {
        @Override
        public String id() {
            return "worldRetransform";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel run = ClassfileSupport.method(model, "run", "()V");
            if (run == null
                || ClassfileSupport.hasCall(run, "io/pzcore/agent/PzCoreAgent", "retransformIsoWorld")) {
                return null;
            }

            CodeTransform code = new CodeTransform() {
                @Override
                public void accept(CodeBuilder builder, CodeElement element) {
                    if (element instanceof InvokeInstruction call
                        && "zombie/iso/IsoWorld".equals(call.owner().asInternalName())
                        && "init".equals(call.name().stringValue())
                        && "()V".equals(call.typeSymbol().descriptorString())) {
                        ClassfileSupport.staticCall(
                            builder, "io/pzcore/agent/PzCoreAgent",
                            "retransformIsoWorld", "()V"
                        );
                    }
                    builder.with(element);
                }
            };
            return ClassfileSupport.routes(List.of(ClassfileSupport.Route.of(
                "run", "()V", MethodTransform.transformingCode(code)
            )));
        }
    }
}

