package io.pzcore.patch.game.zombie.core.textures;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import io.pzcore.patch.api.PatchTarget;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

/**
 * Target: {@code zombie/core/textures/Texture}.
 *
 * <p>{@code collectAllIcons} iterates the shared texture table while the asset
 * threads keep inserting textures, which throws
 * {@code ConcurrentModificationException} and drops every chat icon. The first
 * iteration is routed through a snapshot hook; other iterations are untouched.
 */
@PatchTarget(target = "zombie/core/textures/Texture")
public final class TexturePatch extends ClassPatch {
    private static final String ICONS = "collectAllIcons";
    private static final String ICONS_DESC =
        "(Ljava/util/HashMap;Ljava/util/HashMap;)V";
    private static final String HOOK = "io/pzcore/hook/PzCoreHooks";

    public TexturePatch() {
        super(List.of(new IconSnapshotStep()));
    }

    private static final class IconSnapshotStep implements PatchStep {
        @Override
        public String id() {
            return "textureIconSnapshot";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel icons = ClassfileSupport.method(
                model, ICONS, ICONS_DESC
            );
            if (icons == null
                || ClassfileSupport.hasCall(
                    icons, HOOK, "snapshotEntries"
                )) {
                return null;
            }
            return ClassfileSupport.method(
                ICONS, ICONS_DESC,
                MethodTransform.transformingCode(new CodeTransform() {
                    private boolean replaced;

                    @Override
                    public void accept(
                        CodeBuilder builder, CodeElement element
                    ) {
                        if (!replaced
                            && element instanceof InvokeInstruction call
                            && "java/util/Map".equals(
                                call.owner().asInternalName()
                            )
                            && "entrySet".equals(
                                call.name().stringValue()
                            )
                            && "()Ljava/util/Set;".equals(
                                call.typeSymbol().descriptorString()
                            )) {
                            replaced = true;
                            ClassfileSupport.staticCall(
                                builder, HOOK, "snapshotEntries",
                                "(Ljava/util/Map;)Ljava/util/Set;"
                            );
                            return;
                        }
                        builder.with(element);
                    }
                })
            );
        }
    }
}
