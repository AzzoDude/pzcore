package io.pzcore.patch.game.zombie.core.textures;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.util.List;

/** Target: {@code zombie/core/textures/TextureIDAssetManager}. */
@PatchTarget(target = "zombie/core/textures/TextureIDAssetManager", early = true)
public final class TextureIDAssetManagerPatch extends ClassPatch {

    public TextureIDAssetManagerPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "textureAsset";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "waitFileTask", "()V");
            if (method == null
                || ClassfileSupport.hasCall(
                    method, "io/pzcore/cache/PzCoreAssetBudget", "limit"
                )) {
                return null;
            }
            return ClassfileSupport.method(
                "waitFileTask", "()V",
                MethodTransform.transformingCode(
                    ClassfileSupport.replaceConstant(
                        67108864L,
                        builder -> ClassfileSupport.staticCall(
                            builder, "io/pzcore/cache/PzCoreAssetBudget",
                            "limit", "()J"
                        )
                    )
                )
            );
        }
    }
}

