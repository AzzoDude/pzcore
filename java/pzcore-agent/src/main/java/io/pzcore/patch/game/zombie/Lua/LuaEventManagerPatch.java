package io.pzcore.patch.game.zombie.Lua;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.util.List;
import java.util.function.Predicate;

/** Target: {@code zombie/Lua/LuaEventManager}. */
public final class LuaEventManagerPatch extends ClassPatch {
    private static final String TARGET = "zombie/Lua/LuaEventManager";
    private static final String PRELOAD = "io/pzcore/hook/PzCoreWorldPreload";

    public LuaEventManagerPatch() {
        super(TARGET, false, List.of(new Step()));
    }

    private record Route(
        Predicate<MethodModel> filter, MethodTransform transform
    ) {}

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

    /** Holds queued Lua events while a preload loader owns Lua. */
    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "preloadLuaEvents";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel method = ClassfileSupport.method(
                model, "RunQueuedEvents", "()V"
            );
            if (method == null
                || ClassfileSupport.hasCall(method, PRELOAD, "loaderAlive")) {
                return null;
            }
            MethodTransform transform = MethodTransform.transformingCode(
                ClassfileSupport.prepend(builder -> {
                    ClassfileSupport.staticCall(
                        builder, PRELOAD, "loaderAlive", "()Z"
                    );
                    Label body = builder.newLabel();
                    builder.ifeq(body);
                    builder.return_();
                    builder.labelBinding(body);
                })
            );
            return routes(List.of(route(
                "RunQueuedEvents", "()V", transform
            )));
        }
    }
}
