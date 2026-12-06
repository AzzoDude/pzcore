package io.pzcore.patch.game.zombie.Lua;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

/** Target: {@code zombie/Lua/LuaManager}. */
public final class LuaManagerPatch extends ClassPatch {
    private static final String TARGET = "zombie/Lua/LuaManager";
    private static final String LUA_LOAD_DESC =
        "(Ljava/io/Reader;Ljava/lang/String;Lse/krka/kahlua/vm/KahluaTable;"
            + "Lse/krka/kahlua/vm/ChunkOrigin;)Lse/krka/kahlua/vm/LuaClosure;";
    private static final String LUA_CACHE_DESC =
        "(Ljava/io/Reader;Ljava/lang/String;Ljava/lang/Object;"
            + "Ljava/lang/Object;)Ljava/lang/Object;";

    public LuaManagerPatch() {
        super(TARGET, true, List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "luaManager";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            boolean luaBytes = hasLuaLoad(model);
            ClassTransform composite = null;
            boolean scanHook = false;

            var search = ClassfileSupport.method(
                model, "searchFolders", "(Ljava/net/URI;Ljava/io/File;)V"
            );
            if (search != null
                && !ClassfileSupport.hasCall(
                    search, "io/pzcore/cache/PzCoreLuaScan", "scan"
                )) {
                composite = ClassfileSupport.method(
                    "searchFolders", "(Ljava/net/URI;Ljava/io/File;)V",
                    MethodTransform.transformingCode(ClassfileSupport.prepend(
                        builder -> {
                            builder.aload(0);
                            builder.aload(1);
                            ClassfileSupport.staticCall(
                                builder, "io/pzcore/cache/PzCoreLuaScan", "scan",
                                "(Ljava/net/URI;Ljava/io/File;)Z"
                            );
                            builder.ifThen(Opcode.IFNE,
                                block -> block.return_());
                        }
                    ))
                );
                scanHook = true;
            }

            if (luaBytes) {
                ClassTransform lua = ClassfileSupport.methods(
                    method -> true,
                    MethodTransform.transformingCode(
                        ClassfileSupport.replaceCall(
                            call -> "se/krka/kahlua/luaj/compiler/LuaCompiler"
                                    .equals(call.owner().asInternalName())
                                && "loadis".equals(call.name().stringValue())
                                && LUA_LOAD_DESC.equals(
                                    call.typeSymbol().descriptorString()
                                ),
                            builder -> {
                                ClassfileSupport.staticCall(
                                    builder, "io/pzcore/cache/PzCoreLuaBytecode",
                                    "compileOrLoad", LUA_CACHE_DESC
                                );
                                builder.checkcast(ClassfileSupport.cd(
                                    "se/krka/kahlua/vm/LuaClosure"
                                ));
                            }
                        )
                    )
                );
                composite = composite == null
                    ? lua
                    : composite.andThen(lua);
            }

            return scanHook || luaBytes ? composite : null;
        }
    }

    private static boolean hasLuaLoad(ClassModel model) {
        for (var method : model.methods()) {
            for (var element : ClassfileSupport.elements(method)) {
                if (element instanceof InvokeInstruction call
                    && "se/krka/kahlua/luaj/compiler/LuaCompiler"
                        .equals(call.owner().asInternalName())
                    && "loadis".equals(call.name().stringValue())
                    && LUA_LOAD_DESC.equals(
                        call.typeSymbol().descriptorString()
                    )) {
                    return true;
                }
            }
        }
        return false;
    }
}
