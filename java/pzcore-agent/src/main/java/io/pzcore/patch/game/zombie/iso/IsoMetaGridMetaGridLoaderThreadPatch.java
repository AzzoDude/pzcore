package io.pzcore.patch.game.zombie.iso;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.IncrementInstruction;
import java.util.List;

/** Target: {@code zombie/iso/IsoMetaGrid$MetaGridLoaderThread}. */
public final class IsoMetaGridMetaGridLoaderThreadPatch extends ClassPatch {
    private static final String TARGET =
        "zombie/iso/IsoMetaGrid$MetaGridLoaderThread";

    public IsoMetaGridMetaGridLoaderThreadPatch() {
        super(TARGET, false, List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "metaGridThread";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            int threads = metaGridThreads();
            if (threads == 8) {
                return null;
            }

            MethodModel method = ClassfileSupport.method(
                model, "runInner", "()V"
            );
            if (method == null || method.code().isEmpty()) {
                return null;
            }

            boolean present = false;
            for (CodeElement element : method.code().get()) {
                if (element instanceof IncrementInstruction inc
                    && inc.slot() == 1
                    && inc.constant() == 8) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                return null;
            }

            CodeTransform code = new CodeTransform() {
                @Override
                public void accept(CodeBuilder builder, CodeElement element) {
                    if (element instanceof IncrementInstruction inc
                        && inc.slot() == 1
                        && inc.constant() == 8) {
                        builder.iinc(1, threads);
                    } else {
                        builder.with(element);
                    }
                }
            };
            return ClassfileSupport.method(
                "runInner", "()V", MethodTransform.transformingCode(code)
            );
        }
    }

    private static int metaGridThreads() {
        int threads = Integer.getInteger("pzcore.metagrid.threads", 16);
        return Math.max(2, Math.min(32, threads));
    }
}
