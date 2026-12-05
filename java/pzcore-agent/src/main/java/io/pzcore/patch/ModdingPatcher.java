package io.pzcore.patch;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import io.pzcore.*;
import static io.pzcore.patch.PatchSupport.*;


public final class ModdingPatcher {
    @PzPatch(
        id = "activeMods",
        targets = "zombie/modding/ActiveMods",
        early = true,
        description = "Skip PzCore-only Lua reset"
    )
    public static byte[] patchActiveMods(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("requiresResetLua".equals(method.name)
                    && "(Lzombie/modding/ActiveMods;)Z".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null) {
                return null;
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreHooks".equals(call.owner)
                    && "shouldSkipLuaReset".equals(call.name)) {
                    return null;
                }
            }

            LabelNode proceed = new LabelNode();
            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreHooks",
                "shouldSkipLuaReset",
                "(Ljava/lang/Object;)Z",
                false
            ));
            code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
            code.add(new InsnNode(Opcodes.ICONST_0));
            code.add(new InsnNode(Opcodes.IRETURN));
            code.add(proceed);
            target.instructions.insert(code);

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
            PzCoreLog.info("patched ActiveMods: skip PzCore-only Lua reset");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("ActiveMods patch failed: " + t);
            return null;
        }
    }

    /**
     * Vanilla sleeps asset workers whenever more than 64 MB of direct image
     * buffers are live. That gate, not disk or CPU, is the asset barrier on a
     * large tile-pack list. Replace the literal with a heap-scaled budget.
     */
    @PzPatch(
        id = "luaManager",
        targets = "zombie/Lua/LuaManager",
        early = true,
        description = "Lua directory scan"
    )
    public static byte[] patchLuaManager(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("searchFolders".equals(method.name)
                    && "(Ljava/net/URI;Ljava/io/File;)V".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null) {
                return null;
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreLuaScan".equals(call.owner)) {
                    return null;
                }
            }

            LabelNode proceed = new LabelNode();
            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            code.add(new VarInsnNode(Opcodes.ALOAD, 1));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreLuaScan",
                "scan",
                "(Ljava/net/URI;Ljava/io/File;)Z",
                false
            ));
            code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
            code.add(new InsnNode(Opcodes.RETURN));
            code.add(proceed);
            target.instructions.insert(code);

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
            PzCoreLog.info("patched LuaManager: one path resolution per directory");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("LuaManager patch failed: " + t);
            return null;
        }
    }

    /**
     * Model.CreateShader blocks on the render thread even for an already
     * compiled shader. Answer repeats from a cache on the calling thread.
     */
    @PzPatch(
        id = "zomboidFs",
        targets = "zombie/ZomboidFileSystem",
        early = true,
        description = "Mod tree walk and tile-cache save"
    )
    public static byte[] patchZomboidFileSystem(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            boolean patched = false;
            boolean modWalk = false;

            for (MethodNode method : node.methods) {
                if ("loadModTileDefPropertyStrings".equals(method.name)
                    && "()V".equals(method.desc)) {
                    InsnList code = new InsnList();
                    code.add(new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        "io/pzcore/PzCoreTileCache",
                        "save",
                        "()V",
                        false
                    ));
                    method.instructions.insert(code);
                    patched = true;
                } else if ("loadMod".equals(method.name)
                    && "(Ljava/lang/String;)V".equals(method.desc)) {
                    modWalk |= insertModWalkLoadMod(method);
                } else if ("searchFolders".equals(method.name)
                    && "(Ljava/io/File;)V".equals(method.desc)) {
                    modWalk |= insertModWalkServe(method);
                }
            }

            patched |= modWalk;

            if (!patched) {
                return null;
            }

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

            PzCoreLog.info(
                "patched ZomboidFileSystem: tileCache=true modWalk=" + modWalk
            );
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("ZomboidFileSystem patch failed: " + t);
            return null;
        }
    }

    public static boolean insertModWalkLoadMod(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreModWalk".equals(call.owner)) {
                return false;
            }
        }

        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new VarInsnNode(Opcodes.ALOAD, 1));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreModWalk",
            "enterMod",
            "(Ljava/lang/Object;Ljava/lang/String;)V",
            false
        ));
        method.instructions.insert(code);
        return true;
    }

    public static boolean insertModWalkServe(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call
                && "io/pzcore/PzCoreModWalk".equals(call.owner)) {
                return false;
            }
        }

        LabelNode proceed = new LabelNode();
        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new VarInsnNode(Opcodes.ALOAD, 1));
        code.add(new MethodInsnNode(
            Opcodes.INVOKESTATIC,
            "io/pzcore/PzCoreModWalk",
            "serve",
            "(Ljava/lang/Object;Ljava/io/File;)Z",
            false
        ));
        code.add(new JumpInsnNode(Opcodes.IFEQ, proceed));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(proceed);
        method.instructions.insert(code);
        return true;
    }

    /**
     * Moves ItemPickerJava.Parse to a background thread and joins it before
     * the first Lua event that could touch the same loot tables.
     *
     * The start is placed after ZomboidGlobals.toLua() rather than at the
     * stock call site: Parse reads LuaManager.env, and toLua writes globals
     * into the same environment map. After toLua the main thread only touches
     * Java state until the OnLoadedTileDefinitions event, so the background
     * read cannot race a Lua write.
     */
}
