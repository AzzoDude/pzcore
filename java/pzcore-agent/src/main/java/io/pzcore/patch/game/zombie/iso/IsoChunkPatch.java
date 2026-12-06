package io.pzcore.patch.game.zombie.iso;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

/** Target: {@code zombie/iso/IsoChunk}. */
@PatchTarget(target = "zombie/iso/IsoChunk", early = true)
public final class IsoChunkPatch extends ClassPatch {
    private static final String READ_DESC =
        "(IILjava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;";
    private static final String WRITE_DESC = "(IILjava/nio/ByteBuffer;)V";

    public IsoChunkPatch() {
        super(List.of(new ReadStep(), new WriteStep()));
    }

    private static final class ReadStep implements PatchStep {
        @Override
        public String id() {
            return "chunkRead";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "SafeRead", READ_DESC);
            if (method == null) {
                return null;
            }
            return ClassfileSupport.body("SafeRead", READ_DESC, builder -> {
                builder.iload(0);
                builder.iload(1);
                builder.aload(2);
                ClassfileSupport.staticCall(
                    builder, "io/pzcore/hook/PzCoreHooks", "safeRead", READ_DESC
                );
                builder.areturn();
            });
        }
    }

    private static final class WriteStep implements PatchStep {
        @Override
        public String id() {
            return "chunkWrite";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var method = ClassfileSupport.method(model, "SafeWrite", WRITE_DESC);
            if (method == null) {
                return null;
            }
            CodeTransform code = ClassfileSupport.prepend(builder -> {
                builder.iload(0);
                builder.iload(1);
                ClassfileSupport.staticCall(
                    builder, "io/pzcore/hook/PzCoreHooks",
                    "invalidateCachedChunk", "(II)V"
                );
            });
            code = code.andThen(ClassfileSupport.insertBefore(
                element -> element instanceof InvokeInstruction call
                    && call.opcode() == Opcode.INVOKEVIRTUAL
                    && "unlockForWriting".equals(call.name().stringValue())
                    && "()V".equals(call.typeSymbol().descriptorString()),
                builder -> {
                    builder.iload(0);
                    builder.iload(1);
                    builder.aload(2);
                    ClassfileSupport.staticCall(
                        builder, "io/pzcore/hook/PzCoreHooks", "onChunkWritten",
                        WRITE_DESC
                    );
                }
            ));
            return ClassfileSupport.method(
                "SafeWrite", WRITE_DESC,
                MethodTransform.transformingCode(code)
            );
        }
    }
}

