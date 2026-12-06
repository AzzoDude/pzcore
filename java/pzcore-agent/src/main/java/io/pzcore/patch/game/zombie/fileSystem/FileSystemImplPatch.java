package io.pzcore.patch.game.zombie.fileSystem;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.util.List;

/** Target: {@code zombie/fileSystem/FileSystemImpl}. */
@PatchTarget(target = "zombie/fileSystem/FileSystemImpl", early = true)
public final class FileSystemImplPatch extends ClassPatch {

    public FileSystemImplPatch() {
        super(List.of(new Step(), new CapStep()));
    }

    /** Raises the hardcoded 16 in-flight asset cap during load. */
    private static final class CapStep implements PatchStep {
        @Override
        public String id() { return "assetCap"; }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "updateAsyncTransactions", "()V");
            if (method == null || ClassfileSupport.hasCall(method, "io/pzcore/cache/PzCoreAssetBudget", "inflightCap")) {
                return null;
            }
            return ClassfileSupport.method(
                "updateAsyncTransactions", "()V",
                MethodTransform.transformingCode(ClassfileSupport.replaceBipushWithCall(
                    16, "io/pzcore/cache/PzCoreAssetBudget", "inflightCap", "()I"
                ))
            );
        }
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "fileSystem";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "<init>", "()V");
            if (method == null
                || ClassfileSupport.hasCall(
                    method, "io/pzcore/cache/PzCoreAssetBudget", "assetExecutor"
                )) {
                return null;
            }
            return ClassfileSupport.method(
                "<init>", "()V",
                MethodTransform.transformingCode(
                    ClassfileSupport.replaceCall(
                        call -> "java/util/concurrent/Executors".equals(
                                call.owner().asInternalName()
                            )
                            && "newFixedThreadPool".equals(
                                call.name().stringValue()
                            )
                            && "(I)Ljava/util/concurrent/ExecutorService;".equals(
                                call.typeSymbol().descriptorString()
                            ),
                        builder -> {
                            builder.pop();
                            ClassfileSupport.staticCall(
                                builder, "io/pzcore/cache/PzCoreAssetBudget",
                                "assetExecutor",
                                "()Ljava/util/concurrent/ExecutorService;"
                            );
                        }
                    )
                )
            );
        }
    }
}

