package io.pzcore.patch.game.zombie.core.skinnedmodel;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.util.List;

/**
 * Target: {@code zombie/core/skinnedmodel/ModelManager}.
 *
 * <p>Replaces the {@code loadAnim} call inside {@code loadAnimsFromDir} with
 * {@link io.pzcore.warm.PzCoreAnimPolicy#loadAnim}. On a dedicated server the
 * helper keeps the three clips the body models depend on and skips the rest of
 * the base game's render-only clips; clients and mods are unaffected.
 *
 * <p>The stack shape is unchanged: the receiver, name, mesh and
 * {@code ModAnimations} are already on the stack as the helper's arguments.
 */
@PatchTarget(target = "zombie/core/skinnedmodel/ModelManager", early = true)
public final class ModelManagerPatch extends ClassPatch {
    private static final String TARGET = "zombie/core/skinnedmodel/ModelManager";
    private static final String LOAD_ANIMS_DESC =
        "(Ljava/net/URI;Ljava/net/URI;Ljava/io/File;"
            + "Lzombie/core/skinnedmodel/model/ModelMesh;"
            + "Lzombie/core/skinnedmodel/ModelManager$ModAnimations;"
            + "Ljava/util/ArrayList;)V";
    private static final String LOAD_ANIM_DESC =
        "(Ljava/lang/String;Lzombie/core/skinnedmodel/model/ModelMesh;"
            + "Lzombie/core/skinnedmodel/ModelManager$ModAnimations;)"
            + "Lzombie/core/skinnedmodel/model/AnimationAsset;";
    private static final String HELPER = "io/pzcore/warm/PzCoreAnimPolicy";

    public ModelManagerPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "serverAnimClips";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(
                model, "loadAnimsFromDir", LOAD_ANIMS_DESC
            );
            if (method == null
                || ClassfileSupport.hasCall(method, HELPER, "loadAnim")) {
                return null;
            }
            return ClassfileSupport.method(
                "loadAnimsFromDir", LOAD_ANIMS_DESC,
                MethodTransform.transformingCode(ClassfileSupport.replaceCall(
                    call -> TARGET.equals(call.owner().asInternalName())
                        && "loadAnim".equals(call.name().stringValue())
                        && LOAD_ANIM_DESC.equals(
                            call.typeSymbol().descriptorString()
                        ),
                    builder -> ClassfileSupport.staticCall(
                        builder, HELPER, "loadAnim",
                        "(Ljava/lang/Object;Ljava/lang/String;"
                            + "Ljava/lang/Object;Ljava/lang/Object;)"
                            + "Ljava/lang/Object;"
                    )
                ))
            );
        }
    }
}


