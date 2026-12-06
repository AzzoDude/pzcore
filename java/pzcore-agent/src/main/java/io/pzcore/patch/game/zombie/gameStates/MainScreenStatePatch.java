package io.pzcore.patch.game.zombie.gameStates;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import io.pzcore.patch.api.PatchTarget;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.util.List;

/** Target: {@code zombie/gameStates/MainScreenState}. */
@PatchTarget(target = "zombie/gameStates/MainScreenState")
public final class MainScreenStatePatch extends ClassPatch {
    private static final String STATE_ACTION = "zombie/gameStates/GameStateMachine$StateAction";

    public MainScreenStatePatch() {
        super(List.of(new StartupIdleStep(), new MenuLuaWarmStep(), new MenuWorldPreloadStep()));
    }

    private static MethodModel findUpdate(ClassModel model) {
        for (MethodModel method : model.methods()) {
            if ("update".equals(method.methodName().stringValue())) return method;
        }
        return null;
    }

    /** Idle prefetch and cache warm-up while the menu is up. */
    private static final class StartupIdleStep implements PatchStep {
        @Override
        public String id() { return "startupIdle"; }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel enter = ClassfileSupport.method(model, "enter", "()V");
            if (enter == null) return null;

            boolean hasPrefetch = ClassfileSupport.hasCall(enter, "io/pzcore/agent/PzCoreAgent", "startLoadPrefetch");
            boolean hasPreload = ClassfileSupport.hasCall(enter, "io/pzcore/meta/PzCoreMetaCache", "preloadAsync");
            boolean hasWarm = ClassfileSupport.hasCall(enter, "io/pzcore/warm/PzCoreAnimationWarm", "warmAsync");
            boolean hasTilePreread = ClassfileSupport.hasCall(enter, "io/pzcore/cache/PzCoreTileCache", "prereadAsync");
            boolean hasClassWarm = ClassfileSupport.hasCall(enter, "io/pzcore/warm/PzCoreClassWarm", "warmAsync");
            if (hasPrefetch && hasPreload && hasWarm && hasTilePreread && hasClassWarm) return null;

            MethodTransform transform = MethodTransform.transformingCode(
                ClassfileSupport.prepend(builder -> {
                    if (!hasClassWarm) ClassfileSupport.staticCall(builder, "io/pzcore/warm/PzCoreClassWarm", "warmAsync", "()V");
                    if (!hasTilePreread) ClassfileSupport.staticCall(builder, "io/pzcore/cache/PzCoreTileCache", "prereadAsync", "()V");
                    if (!hasWarm) ClassfileSupport.staticCall(builder, "io/pzcore/warm/PzCoreAnimationWarm", "warmAsync", "()V");
                    if (!hasPreload) ClassfileSupport.staticCall(builder, "io/pzcore/meta/PzCoreMetaCache", "preloadAsync", "()V");
                    if (!hasPrefetch) ClassfileSupport.staticCall(builder, "io/pzcore/agent/PzCoreAgent", "startLoadPrefetch", "()V");
                })
            );
            return ClassfileSupport.routes(List.of(ClassfileSupport.Route.of("enter", "()V", transform)));
        }
    }

    /** Warm the Lua interpreter while the menu is up. */
    private static final class MenuLuaWarmStep implements PatchStep {
        @Override
        public String id() { return "menuLuaWarm"; }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel update = findUpdate(model);
            if (update == null || ClassfileSupport.hasCall(update, "io/pzcore/warm/PzCoreLuaWarm", "tick")) return null;
            return ClassfileSupport.routes(List.of(ClassfileSupport.Route.of(
                "update", update.methodTypeSymbol().descriptorString(),
                MethodTransform.transformingCode(ClassfileSupport.prepend(
                    b -> ClassfileSupport.staticCall(b, "io/pzcore/warm/PzCoreLuaWarm", "tick", "()V")))
            )));
        }
    }

    /** Run the world preload probe from the menu idle loop. */
    private static final class MenuWorldPreloadStep implements PatchStep {
        @Override
        public String id() { return "menuWorldPreload"; }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel update = findUpdate(model);
            if (update == null || ClassfileSupport.hasCall(update, "io/pzcore/hook/PzCoreWorldPreload", "tick")) return null;
            MethodTransform transform = MethodTransform.transformingCode(ClassfileSupport.prepend(builder -> {
                ClassfileSupport.staticCall(builder, "io/pzcore/hook/PzCoreWorldPreload", "tick", "()V");
                ClassfileSupport.staticCall(builder, "io/pzcore/hook/PzCoreWorldPreload", "shouldBlockMenu", "()Z");
                Label body = builder.newLabel();
                builder.ifeq(body);
                builder.getstatic(ClassfileSupport.cd(STATE_ACTION), "Remain", ClassfileSupport.cd(STATE_ACTION));
                builder.areturn();
                builder.labelBinding(body);
            }));
            return ClassfileSupport.routes(List.of(ClassfileSupport.Route.of("update", update.methodTypeSymbol().descriptorString(), transform)));
        }
    }
}
