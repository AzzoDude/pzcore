package io.pzcore.patch.game.zombie;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

/** Target: {@code zombie/ZomboidFileSystem}. */
@PatchTarget(target = "zombie/ZomboidFileSystem", early = true)
public final class ZomboidFileSystemPatch extends ClassPatch {

    public ZomboidFileSystemPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "zomboidFs";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            ClassTransform composite = null;

            var tile = ClassfileSupport.method(
                model, "loadModTileDefPropertyStrings", "()V"
            );
            if (tile != null) {
                composite = ClassfileSupport.method(
                    "loadModTileDefPropertyStrings", "()V",
                    MethodTransform.transformingCode(ClassfileSupport.prepend(
                        builder -> ClassfileSupport.staticCall(
                            builder, "io/pzcore/cache/PzCoreTileCache", "save", "()V"
                        )
                    ))
                );
            }

            var tileDefs = ClassfileSupport.method(model, "loadModTileDefs", "()V");
            if (tileDefs != null
                && !ClassfileSupport.hasCall(tileDefs, "io/pzcore/cache/PzCoreTileCache", "save")) {
                ClassTransform transform = ClassfileSupport.method(
                    "loadModTileDefs", "()V",
                    MethodTransform.transformingCode(ClassfileSupport.prepend(
                        builder -> ClassfileSupport.staticCall(
                            builder, "io/pzcore/cache/PzCoreTileCache", "save", "()V"
                        )
                    ))
                );
                composite = composite == null ? transform : composite.andThen(transform);
            }

            var loadMod = ClassfileSupport.method(
                model, "loadMod", "(Ljava/lang/String;)V"
            );
            if (loadMod != null
                && !hasOwnerCall(loadMod, "io/pzcore/cache/PzCoreModWalk")) {
                ClassTransform transform = ClassfileSupport.method(
                    "loadMod", "(Ljava/lang/String;)V",
                    MethodTransform.transformingCode(ClassfileSupport.prepend(
                        builder -> {
                            builder.aload(0);
                            builder.aload(1);
                            ClassfileSupport.staticCall(
                                builder, "io/pzcore/cache/PzCoreModWalk",
                                "enterMod",
                                "(Ljava/lang/Object;Ljava/lang/String;)V"
                            );
                        }
                    ))
                );
                composite = composite == null
                    ? transform
                    : composite.andThen(transform);
            }

            var search = ClassfileSupport.method(
                model, "searchFolders", "(Ljava/io/File;)V"
            );
            if (search != null
                && !hasOwnerCall(search, "io/pzcore/cache/PzCoreModWalk")) {
                ClassTransform transform = ClassfileSupport.method(
                    "searchFolders", "(Ljava/io/File;)V",
                    MethodTransform.transformingCode(ClassfileSupport.prepend(
                        builder -> {
                            builder.aload(0);
                            builder.aload(1);
                            ClassfileSupport.staticCall(
                                builder, "io/pzcore/cache/PzCoreModWalk", "serve",
                                "(Ljava/lang/Object;Ljava/io/File;)Z"
                            );
                            builder.ifThen(Opcode.IFNE,
                                block -> block.return_());
                        }
                    ))
                );
                composite = composite == null
                    ? transform
                    : composite.andThen(transform);
            }

            return composite;
        }
    }

    private static boolean hasOwnerCall(MethodModel method, String owner) {
        for (CodeElement element : ClassfileSupport.elements(method)) {
            if (element instanceof InvokeInstruction call
                && owner.equals(call.owner().asInternalName())) {
                return true;
            }
        }
        return false;
    }
}

