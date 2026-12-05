package io.pzcore.patch;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import io.pzcore.*;
import static io.pzcore.patch.PatchSupport.*;


public final class ModelPatcher {
    @PzPatch(
        id = "isoPlayer",
        targets = "zombie/characters/IsoPlayer",
        early = true,
        description = "Player constructor timing"
    )
    public static byte[] patchIsoPlayer(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            int patched = 0;
            for (MethodNode method : node.methods) {
                if (!"<init>".equals(method.name)) {
                    continue;
                }
                if (!"(Lzombie/iso/IsoCell;Lzombie/characters/SurvivorDesc;III)V".equals(method.desc)
                    && !"(Lzombie/iso/IsoCell;Lzombie/characters/SurvivorDesc;IIIZ)V".equals(method.desc)) {
                    continue;
                }

                boolean already = false;
                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    if (insn instanceof MethodInsnNode call
                        && "io/pzcore/PzCoreLoadProfiler".equals(call.owner)) {
                        already = true;
                        break;
                    }
                }
                if (already) {
                    continue;
                }

                method.instructions.insert(markInsns("playerCtorStart"));
                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    if (insn.getOpcode() == Opcodes.RETURN) {
                        method.instructions.insertBefore(
                            insn, markInsns("playerCtorEnd")
                        );
                    }
                }

                // Only the human constructor has the player visual/dress path.
                if ("(Lzombie/iso/IsoCell;Lzombie/characters/SurvivorDesc;III)V".equals(method.desc)) {
                    AbstractInsnNode superCall = findLastCall(
                        method, "zombie/characters/IsoLivingCharacter", "<init>",
                        "(Lzombie/iso/IsoCell;FFF)V"
                    );
                    if (superCall != null) {
                        insertMarkAfter(method, superCall, "playerSuper");
                    }

                    for (AbstractInsnNode insn : method.instructions.toArray()) {
                        if (insn instanceof FieldInsnNode field
                            && field.getOpcode() == Opcodes.PUTFIELD
                            && "baseVisual".equals(field.name)) {
                            method.instructions.insert(insn, markInsns("playerVisual"));
                        }
                    }

                    AbstractInsnNode items = findLastCall(
                        method, null, "initWornItems", "(Ljava/lang/String;)V"
                    );
                    if (items != null) {
                        insertMarkAfter(method, items, "playerItems");
                    }

                    AbstractInsnNode dress = findLastCall(
                        method, null, "Dressup",
                        "(Lzombie/characters/SurvivorDesc;)V"
                    );
                    if (dress != null) {
                        insertMarkAfter(method, dress, "playerDress");
                    }

                    AbstractInsnNode sprites = findLastCall(
                        method, null, "InitSpriteParts",
                        "(Lzombie/characters/SurvivorDesc;)V"
                    );
                    if (sprites != null) {
                        insertMarkAfter(method, sprites, "playerSprites");
                    }

                    AbstractInsnNode event = findEventTrigger(
                        method, "OnCreateLivingCharacter"
                    );
                    if (event != null) {
                        insertMarkAfter(method, event, "playerEvent");
                    }

                    // The tail after the Lua event is the remaining cold block:
                    // descriptor/traits, then the first
                    // ActionGroup.getActionGroup("player"), then state setup.
                    // Split each one so the next run names the owner.
                    AbstractInsnNode descInstance = findLastCall(
                        method, "zombie/characters/SurvivorDesc", "setInstance",
                        "(Lzombie/characters/IsoGameCharacter;)V"
                    );
                    if (descInstance != null) {
                        insertMarkAfter(method, descInstance, "playerDesc");
                    }

                    AbstractInsnNode context = findLastCall(
                        method, null, "getActionContext",
                        "()Lzombie/characters/action/ActionContext;"
                    );
                    if (context != null) {
                        insertMarkBefore(method, context, "playerContextStart");
                        insertMarkAfter(method, context, "playerContext");
                    }

                    AbstractInsnNode group = findLastCall(
                        method, "zombie/characters/action/ActionGroup",
                        "getActionGroup",
                        "(Ljava/lang/String;)Lzombie/characters/action/ActionGroup;"
                    );
                    if (group != null) {
                        insertMarkAfter(method, group, "playerActionGroup");
                    }

                    AbstractInsnNode states = findLastCall(
                        method, null, "initializeStates", "()V"
                    );
                    if (states != null) {
                        insertMarkBefore(method, states, "playerStatesStart");
                        insertMarkAfter(method, states, "playerStates");
                    }

                    AbstractInsnNode fmod = findLastCall(
                        method, null, "initFMODParameters", "()V"
                    );
                    if (fmod != null) {
                        insertMarkAfter(method, fmod, "playerFmod");
                    }
                }
                patched++;
            }

            if (patched == 0) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            PzCoreLog.info("patched IsoPlayer: constructor timing");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("IsoPlayer timing patch failed: " + t);
            return null;
        }
    }

    @PzPatch(
        id = "model",
        targets = "zombie/core/skinnedmodel/model/Model",
        early = true,
        description = "Model shader cache"
    )
    public static byte[] patchModel(byte[] classfileBuffer) {
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            MethodNode target = null;
            for (MethodNode method : node.methods) {
                if ("CreateShader".equals(method.name)
                    && "(Ljava/lang/String;)V".equals(method.desc)) {
                    target = method;
                    break;
                }
            }
            if (target == null) {
                return null;
            }

            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                    && "io/pzcore/PzCoreShaderCache".equals(call.owner)) {
                    return null;
                }
            }

            // Record the shader after the original body created it.
            for (AbstractInsnNode insn : target.instructions.toArray()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    InsnList record = new InsnList();
                    record.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    record.add(new VarInsnNode(Opcodes.ALOAD, 1));
                    record.add(new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        "io/pzcore/PzCoreShaderCache",
                        "record",
                        "(Ljava/lang/Object;Ljava/lang/String;)V",
                        false
                    ));
                    target.instructions.insertBefore(insn, record);
                }
            }

            LabelNode proceed = new LabelNode();
            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            code.add(new VarInsnNode(Opcodes.ALOAD, 1));
            code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "io/pzcore/PzCoreShaderCache",
                "tryHit",
                "(Ljava/lang/Object;Ljava/lang/String;)Z",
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
            PzCoreLog.info("patched Model: shader cache");
            return writer.toByteArray();
        } catch (Throwable t) {
            PzCoreLog.warn("Model shader cache patch failed: " + t);
            return null;
        }
    }

}
