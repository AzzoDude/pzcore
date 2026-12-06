package io.pzcore.patch.game.zombie.gameStates;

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
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Target: {@code zombie/gameStates/GameLoadingState}. */
@PatchTarget(target = "zombie/gameStates/GameLoadingState")
public final class GameLoadingStatePatch extends ClassPatch {
    private static final String PROFILER = "io/pzcore/hook/PzCoreLoadProfiler";
    private static final String PRELOAD = "io/pzcore/hook/PzCoreWorldPreload";
    private static final String UPDATE_DESC =
        "()Lzombie/gameStates/GameStateMachine$StateAction;";
    private static final String ASSET_START =
        "bWaitForAssetLoadingToFinish2 start";
    private static final String ASSET_END =
        "bWaitForAssetLoadingToFinish2 end";

    public GameLoadingStatePatch() {
        super(List.of(new GameLoadingStep(), new AdoptStep()));
    }

    private record Route(
        Predicate<MethodModel> filter, MethodTransform transform
    ) {}

    /**
     * Routes each method to its transforms in one class transform. This keeps
     * methods independent: class-transform composition would intersect the
     * method filters instead of handling each method separately.
     */
    private static ClassTransform routes(List<Route> routes) {
        return new ClassTransform() {
            @Override
            public void accept(ClassBuilder builder, ClassElement element) {
                if (element instanceof MethodModel method) {
                    MethodTransform combined = null;
                    for (Route route : routes) {
                        if (route.filter().test(method)) {
                            combined = combined == null
                                ? route.transform()
                                : combined.andThen(route.transform());
                        }
                    }
                    if (combined != null) {
                        builder.transformMethod(method, combined);
                        return;
                    }
                }
                builder.with(element);
            }
        };
    }

    private static Route route(
        String name, String desc, MethodTransform transform
    ) {
        return new Route(
            method -> name.equals(method.methodName().stringValue())
                && desc.equals(method.methodTypeSymbol().descriptorString()),
            transform
        );
    }

    private static MethodTransform prepend(
        String owner, String name, String desc
    ) {
        return MethodTransform.transformingCode(ClassfileSupport.prepend(
            builder -> ClassfileSupport.staticCall(
                builder, owner, name, desc
            )
        ));
    }

    private static final class GameLoadingStep implements PatchStep {
        @Override
        public String id() {
            return "gameLoading";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            List<Route> routes = new ArrayList<>();

            MethodModel enter = ClassfileSupport.method(model, "enter", "()V");
            if (enter != null) {
                routes.add(route(
                    "enter", "()V", prepend(PROFILER, "beginLoad", "()V")
                ));
            }

            MethodModel done = ClassfileSupport.method(
                model, "SendDone", "()V"
            );
            if (done != null) {
                routes.add(route(
                    "SendDone", "()V", prepend(PROFILER, "sendDone", "()V")
                ));
            }

            Route assetWait = assetWait(model);
            if (assetWait != null) {
                routes.add(assetWait);
            }

            MethodModel update = ClassfileSupport.method(
                model, "update", UPDATE_DESC
            );
            if (update != null
                && !ClassfileSupport.hasCall(update, PROFILER, "postTick")) {
                routes.add(route(
                    "update", UPDATE_DESC,
                    prepend(PROFILER, "postTick", "()V")
                ));
            }

            MethodModel exit = ClassfileSupport.method(model, "exit", "()V");
            if (exit != null
                && !ClassfileSupport.hasCall(exit, PROFILER, "postExit")) {
                routes.add(route(
                    "exit", "()V", prepend(PROFILER, "postExit", "()V")
                ));
            }

            return routes.isEmpty() ? null : routes(routes);
        }
    }

    private static final class AdoptStep implements PatchStep {
        @Override
        public String id() {
            return "gameLoadingAdopt";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel enter = ClassfileSupport.method(model, "enter", "()V");
            if (enter == null
                || ClassfileSupport.hasCall(enter, PRELOAD, "skipEnter")) {
                return null;
            }
            MethodTransform transform = MethodTransform.transformingCode(
                ClassfileSupport.prepend(builder -> {
                    builder.aload(0);
                    ClassfileSupport.staticCall(
                        builder, PRELOAD, "skipEnter", "(Ljava/lang/Object;)Z"
                    );
                    Label body = builder.newLabel();
                    builder.ifeq(body);
                    builder.return_();
                    builder.labelBinding(body);
                })
            );
            return routes(List.of(route("enter", "()V", transform)));
        }
    }

    /**
     * Times the asset barrier: the loading thread waits until ModelManager has
     * finished animations and the file system queue is empty.
     */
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

    private static Route assetWait(ClassModel model) {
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
                            if (element instanceof ConstantInstruction constant) {
                                Object value = constant.constantValue();
                                if (ASSET_START.equals(value)) {
                                    sawStart = true;
                                } else if (ASSET_END.equals(value)) {
                                    sawEnd = true;
                                }
                            } else if (element instanceof InvokeInstruction call) {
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
            return route(name, desc, transform);
        }
        return null;
    }
}

