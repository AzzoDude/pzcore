package io.pzcore.patch.game.zombie.gameStates;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodTransform;
import java.lang.constant.ClassDesc;
import java.util.List;

/** Target: {@code zombie/gameStates/LoadingQueueState}. */
@PatchTarget(target = "zombie/gameStates/LoadingQueueState")
public final class LoadingQueueStatePatch extends ClassPatch {
    private static final String TARGET = "zombie/gameStates/LoadingQueueState";
    private static final String PRELOAD = "io/pzcore/hook/PzCoreWorldPreload";
    private static final String GAME_LOADING =
        "zombie/gameStates/GameLoadingState";
    private static final String MAIN_SCREEN =
        "zombie/gameStates/MainScreenState";
    private static final String REDIRECT_DESC =
        "()Lzombie/gameStates/GameState;";

    public LoadingQueueStatePatch() {
        super(List.of(new Step()));
    }


    /** Adopts a preloaded world instead of starting a new load. */
    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "loadingAdopt";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            if (ClassfileSupport.method(
                model, "redirectState", REDIRECT_DESC
            ) == null) {
                return null;
            }
            MethodTransform transform = MethodTransform.transformingCode(
                ClassfileSupport.replaceBody(builder -> {
                    ClassfileSupport.staticCall(
                        builder, PRELOAD, "adopt", "()Ljava/lang/Object;"
                    );
                    builder.checkcast(ClassfileSupport.cd(GAME_LOADING));
                    builder.astore(1);
                    builder.aload(1);

                    Label stock = builder.newLabel();
                    Label fresh = builder.newLabel();
                    builder.ifnull(stock);
                    builder.aload(1);
                    builder.areturn();

                    builder.labelBinding(stock);
                    builder.getstatic(
                        ClassfileSupport.cd(TARGET), "cancel",
                        ClassDesc.ofDescriptor("Z")
                    );
                    builder.ifeq(fresh);
                    ClassfileSupport.newObject(builder, MAIN_SCREEN);
                    ClassfileSupport.construct(builder, MAIN_SCREEN, "()V");
                    builder.areturn();

                    builder.labelBinding(fresh);
                    ClassfileSupport.newObject(builder, GAME_LOADING);
                    ClassfileSupport.construct(builder, GAME_LOADING, "()V");
                    builder.areturn();
                })
            );
            return ClassfileSupport.routes(List.of(ClassfileSupport.Route.of(
                "redirectState", REDIRECT_DESC, transform
            )));
        }
    }
}


