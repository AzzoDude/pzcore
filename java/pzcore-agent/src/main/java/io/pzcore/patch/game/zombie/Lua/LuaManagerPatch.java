package io.pzcore.patch.game.zombie.Lua;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchTarget;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

/**
 * Target: {@code zombie/Lua/LuaManager}.
 *
 * <p>Two separate steps on purpose: {@link ClassPatch#apply} runs one
 * transform per step. Chaining two {@code transformingMethods()} transforms
 * with {@code andThen()} intersects their method filters in the JDK, which
 * would silently drop the cache step.
 */
@PatchTarget(target = "zombie/Lua/LuaManager", early = true)
public final class LuaManagerPatch extends ClassPatch {

    // 42.22.x and older: loadis(Reader, String, KahluaTable)
    private static final String LUA_LOAD_DESC_3 =
        "(Ljava/io/Reader;Ljava/lang/String;Lse/krka/kahlua/vm/KahluaTable;)"
            + "Lse/krka/kahlua/vm/LuaClosure;";
    // 42.23+: loadis(Reader, String, KahluaTable, ChunkOrigin)
    private static final String LUA_LOAD_DESC_4 =
        "(Ljava/io/Reader;Ljava/lang/String;Lse/krka/kahlua/vm/KahluaTable;"
            + "Lse/krka/kahlua/vm/ChunkOrigin;)"
            + "Lse/krka/kahlua/vm/LuaClosure;";
    private static final String LUA_CACHE_DESC =
        "(Ljava/io/Reader;Ljava/lang/String;Ljava/lang/Object;"
            + "Ljava/lang/Object;)Ljava/lang/Object;";

    public LuaManagerPatch() {
        super(List.of(new ScanStep(), new CacheStep(), new ChecksumStep()));
    }

    /** Skips directory listings PzCoreLuaScan has already resolved. */
    private static final class ScanStep implements PatchStep {
        @Override
        public String id() {
            return "luaScan";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var search = ClassfileSupport.method(
                model, "searchFolders", "(Ljava/net/URI;Ljava/io/File;)V"
            );
            if (search == null
                || ClassfileSupport.hasCall(
                    search, "io/pzcore/cache/PzCoreLuaScan", "scan"
                )) {
                return null;
            }
            return ClassfileSupport.method(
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
        }
    }

    /**
     * Replaces the {@code LuaCompiler.loadis} call in {@code RunLuaInternal}
     * with the persistent cache. The three argument overload needs a null
     * origin pushed first so both builds share the same cache entry point.
     */
    private static final class CacheStep implements PatchStep {
        @Override
        public String id() {
            return "luaCache";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            if (!hasLuaLoad(model, LUA_LOAD_DESC_3)
                && !hasLuaLoad(model, LUA_LOAD_DESC_4)) {
                return null;
            }

            return ClassfileSupport.methods(
                method -> true,
                MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void accept(CodeBuilder builder, CodeElement element) {
                        if (element instanceof InvokeInstruction call) {
                            if (isLoad(call, LUA_LOAD_DESC_3)) {
                                builder.aconst_null();
                                emitCache(builder);
                                return;
                            }
                            if (isLoad(call, LUA_LOAD_DESC_4)) {
                                emitCache(builder);
                                return;
                            }
                        }
                        builder.with(element);
                    }
                })
            );
        }
    }

    private static void emitCache(CodeBuilder builder) {
        ClassfileSupport.staticCall(
            builder, "io/pzcore/cache/PzCoreLuaBytecode",
            "compileOrLoad", LUA_CACHE_DESC
        );
        builder.checkcast(ClassfileSupport.cd("se/krka/kahlua/vm/LuaClosure"));
    }

    /**
     * Caches the final Lua network checksum by file fingerprint so warm boots
     * skip re-reading every Lua file for SHA hashing.
     */
    private static final class ChecksumStep implements PatchStep {
        private static final String CHECK = "io/pzcore/hook/PzCoreScriptChecksum";
        private static final String CS = "zombie/network/NetChecksum$Checksummer";

        @Override
        public String id() {
            return "luaChecksum";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var init = ClassfileSupport.method(model, "initChecksum", "()V");
            var finish = ClassfileSupport.method(model, "finishChecksum", "()V");
            var load = ClassfileSupport.method(model, "LoadDirBase", "(Ljava/lang/String;Z)V");
            if (init == null || finish == null || load == null) {
                return null;
            }
            if (ClassfileSupport.hasCall(init, CHECK, "begin")) {
                return null;
            }

            return ClassfileSupport.methods(
                method -> {
                    String n = method.methodName().stringValue();
                    String d = method.methodTypeSymbol().descriptorString();
                    return ("initChecksum".equals(n) && "()V".equals(d))
                        || ("finishChecksum".equals(n) && "()V".equals(d))
                        || ("LoadDirBase".equals(n) && "(Ljava/lang/String;Z)V".equals(d));
                },
                MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void accept(CodeBuilder builder, CodeElement element) {
                        if (element instanceof InvokeInstruction call
                            && CS.equals(call.owner().asInternalName())) {
                            String name = call.name().stringValue();
                            String desc = call.typeSymbol().descriptorString();
                            // checksummer.reset()V -> begin("lua"); checksummer.reset()
                            if ("reset".equals(name) && "()V".equals(desc)) {
                                builder.ldc("lua");
                                ClassfileSupport.staticCall(builder, CHECK, "begin", "(Ljava/lang/String;)V");
                                builder.with(element);
                                return;
                            }
                            // checksummer.addFile(String,String)V -> PzCoreScriptChecksum.addFile(checksummer, rel, abs)
                            if ("addFile".equals(name) && "(Ljava/lang/String;Ljava/lang/String;)V".equals(desc)) {
                                // stack: checksummer, rel, abs
                                ClassfileSupport.staticCall(builder, CHECK, "addFile",
                                    "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)V");
                                return;
                            }
                            // checksummer.checksumToString()String -> PzCoreScriptChecksum.checksumToString(checksummer)
                            if ("checksumToString".equals(name) && "()Ljava/lang/String;".equals(desc)) {
                                ClassfileSupport.staticCall(builder, CHECK, "checksumToString",
                                    "(Ljava/lang/Object;)Ljava/lang/String;");
                                return;
                            }
                        }
                        builder.with(element);
                    }
                })
            );
        }
    }

    private static boolean hasLuaLoad(ClassModel model, String desc) {
        for (var method : model.methods()) {
            for (var element : ClassfileSupport.elements(method)) {
                if (element instanceof InvokeInstruction call
                    && isLoad(call, desc)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLoad(InvokeInstruction call, String desc) {
        return "se/krka/kahlua/luaj/compiler/LuaCompiler"
                .equals(call.owner().asInternalName())
            && "loadis".equals(call.name().stringValue())
            && desc.equals(call.typeSymbol().descriptorString());
    }
}

