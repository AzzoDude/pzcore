package io.pzcore.patch;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import io.pzcore.PzCoreLog;

/** Makes the post-map-zones warm and the player load share one cached group. */
public final class ActionPatcher {
    private ActionPatcher() {}

    @PzPatch(
        id = "actionGroup",
        targets = "zombie/characters/action/ActionGroup",
        early = true,
        description = "Synchronized action-group warm"
    )
    public static byte[] patchActionGroup(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            for (MethodNode method : node.methods) {
                if ("getActionGroup".equals(method.name)
                    && "(Ljava/lang/String;)Lzombie/characters/action/ActionGroup;"
                        .equals(method.desc)
                    && (method.access & Opcodes.ACC_SYNCHRONIZED) == 0) {
                    method.access |= Opcodes.ACC_SYNCHRONIZED;
                    patched = true;
                }
            }

            if (!patched) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched ActionGroup: synchronized warm/load");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("ActionGroup patch failed: " + t);
            return null;
        }
    }
}
