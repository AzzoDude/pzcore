package io.pzcore.patch;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import io.pzcore.*;
import static io.pzcore.patch.PatchSupport.*;


public final class MetaGridPatcher {
    public static int metaGridThreads() {
        int threads = Integer.getInteger("pzcore.metagrid.threads", 16);
        return Math.max(2, Math.min(32, threads));
    }

    @PzPatch(
        id = "metaGrid",
        targets = "zombie/iso/IsoMetaGrid",
        description = "Meta-grid cache and loader threads"
    )
    public static byte[] patchIsoMetaGrid(byte[] classfileBuffer) {
        try {
            int threads = metaGridThreads();

            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            for (MethodNode method : node.methods) {
                if ("<init>".equals(method.name) && "()V".equals(method.desc)) {
                    if (threads != 8) {
                        patched |= replaceThreadArraySize(method, threads);
                    }
                } else if ("CreateStep1".equals(method.name)
                    && "()V".equals(method.desc)) {
                    if (threads != 8) {
                        patched |= replaceBipush8(method, threads);
                        patched |= insertThreadArrayGuard(method, threads);
                    }
                    patched |= insertMetaCacheLoad(method);
                } else if ("CreateStep2".equals(method.name)
                    && "()V".equals(method.desc)) {
                    if (threads != 8) {
                        patched |= replaceBipush8(method, threads);
                    }
                    patched |= insertMetaCacheSkip(method);
                    patched |= insertMetaCacheSave(method);
                } else if ("loadCells".equals(method.name)
                    && "(Ljava/lang/String;Ljava/lang/String;Lzombie/util/lambda/QuadConsumer;)V".equals(method.desc)) {
                    patched |= insertFastLoadCells(method);
                }
            }

            if (!patched) {
                return null;
            }

            // The early-return guards add new branch targets, so the whole
            // frame table must be regenerated (COMPUTE_MAXS alone leaves the
            // verifier without a frame at the new labels).
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES) {
                @Override
                protected String getCommonSuperClass(String type1, String type2) {
                    try {
                        return super.getCommonSuperClass(type1, type2);
                    } catch (Throwable t) {
                        return "java/lang/Object";
                    }
                }
            };
            node.accept(writer);
            PzCoreLog.info("patched IsoMetaGrid: threads=" + threads + " metaCache=true");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoMetaGrid patch failed: " + t);
            return null;
        }
    }

    public static boolean insertFastLoadCells(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreMetaGrid".equals(call.owner)) {
                return false;
            }
        }

        LabelNode proceed = new LabelNode();
        InsnList code = new InsnList();
        for (int i = 0; i < 4; i++) {
            code.add(new VarInsnNode(Opcodes.ALOAD, i));
        }
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreMetaGrid",
            "loadCellsFast",
            "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;)Z",
            false
        ));
        code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(proceed);
        method.instructions.insert(code);
        return true;
    }

    public static boolean insertThreadArrayGuard(MethodNode method, int threads) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreMetaCache".equals(call.owner)
                && "ensureThreadArray".equals(call.name)) {
                return false;
            }
        }

        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new IntInsnNode(Opcodes.BIPUSH, threads));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreMetaCache",
            "ensureThreadArray",
            "(Ljava/lang/Object;I)V",
            false
        ));
        method.instructions.insert(code);
        return true;
    }

    public static boolean insertMetaCacheLoad(MethodNode method) {
        AbstractInsnNode anchor = null;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof FieldInsnNode field
                && field.getOpcode() == Opcodes.PUTFIELD
                && "zombie/iso/IsoMetaGrid".equals(field.owner)
                && "createStartTime".equals(field.name)
                && "J".equals(field.desc)) {
                anchor = field;
            }
        }
        if (anchor == null) {
            return false;
        }

        LabelNode proceed = new LabelNode();
        InsnList code = new InsnList();
        code.add(markInsns("metaSetup"));
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreMetaCache",
            "tryLoad",
            "(Ljava/lang/Object;)Z",
            false
        ));
        code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(proceed);
        method.instructions.insert(anchor, code);
        return true;
    }

    public static boolean insertMetaCacheSkip(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreMetaCache".equals(call.owner)
                && "wasLoaded".equals(call.name)) {
                return false;
            }
        }

        LabelNode proceed = new LabelNode();
        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreMetaCache",
            "wasLoaded",
            "(Ljava/lang/Object;)Z",
            false
        ));
        code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(proceed);
        method.instructions.insert(code);
        return true;
    }

    public static boolean insertMetaCacheSave(MethodNode method) {
        AbstractInsnNode lastReturn = null;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn.getOpcode() == Opcodes.RETURN) {
                lastReturn = insn;
            }
        }
        if (lastReturn == null) {
            return false;
        }

        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreMetaCache",
            "saveAsync",
            "(Ljava/lang/Object;)V",
            false
        ));
        method.instructions.insertBefore(lastReturn, code);
        return true;
    }

    public static boolean replaceThreadArraySize(MethodNode method, int threads) {
        boolean patched = false;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof IntInsnNode push
                && push.getOpcode() == Opcodes.BIPUSH
                && push.operand == 8) {
                AbstractInsnNode next = push.getNext();
                if (next instanceof TypeInsnNode array
                    && array.getOpcode() == Opcodes.ANEWARRAY
                    && "zombie/iso/IsoMetaGrid$MetaGridLoaderThread".equals(array.desc)) {
                    push.operand = threads;
                    patched = true;
                }
            }
        }
        return patched;
    }

    public static boolean replaceBipush8(MethodNode method, int threads) {
        boolean patched = false;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof IntInsnNode push
                && push.getOpcode() == Opcodes.BIPUSH
                && push.operand == 8) {
                push.operand = threads;
                patched = true;
            }
        }
        return patched;
    }

    @PzPatch(
        id = "metaGridThread",
        targets = "zombie/iso/IsoMetaGrid$MetaGridLoaderThread",
        description = "Meta-grid loader stride"
    )
    public static byte[] patchMetaGridThread(byte[] classfileBuffer) {
        try {
            int threads = metaGridThreads();
            if (threads == 8) {
                return null;
            }

            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            for (MethodNode method : node.methods) {
                if (!"runInner".equals(method.name) || !"()V".equals(method.desc)) {
                    continue;
                }

                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    if (insn instanceof IincInsnNode inc
                        && inc.var == 1
                        && inc.incr == 8) {
                        inc.incr = threads;
                        patched = true;
                    }
                }
            }

            if (!patched) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched MetaGridLoaderThread: stride=" + threads);
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("MetaGridLoaderThread patch failed: " + t);
            return null;
        }
    }

    /**
     * Starts the low-priority prefetch while the game is idle: at the TIS/Bink
     * logos and again at the main menu. MainScreenState is the fallback for
     * mods or launch options that skip the logos. Idempotent on the Java side.
     */
}
