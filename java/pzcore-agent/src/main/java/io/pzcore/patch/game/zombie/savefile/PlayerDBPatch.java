package io.pzcore.patch.game.zombie.savefile;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import io.pzcore.patch.api.PatchTarget;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.util.ArrayList;
import java.util.List;

/** Target: {@code zombie/savefile/PlayerDB}. */
@PatchTarget(target = "zombie/savefile/PlayerDB", early = true)
public final class PlayerDBPatch extends ClassPatch {
    public PlayerDBPatch() {
        super(List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() { return "playerDb"; }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            MethodModel local = ClassfileSupport.method(model, "loadLocalPlayer", "(I)Z");
            MethodModel load = ClassfileSupport.method(model, "loadPlayer", "(ILzombie/characters/IsoPlayer;)Z");
            if (local == null || load == null || ClassfileSupport.hasCall(local, "io/pzcore/hook/PzCoreLoadProfiler", "mark")) return null;

            List<ClassfileSupport.Route> routes = new ArrayList<>();
            CodeTransform localCode = ClassfileSupport.prepend(b -> ClassfileSupport.mark(b, "playerLoadStart"));
            localCode = ClassfileSupport.chain(localCode, ClassfileSupport.insertAfterLastCall(local,
                "zombie/characters/IsoPlayer", "<init>", "(Lzombie/iso/IsoCell;)V", b -> ClassfileSupport.mark(b, "playerCreate")));
            routes.add(ClassfileSupport.Route.of("loadLocalPlayer", "(I)Z", MethodTransform.transformingCode(localCode)));

            CodeTransform loadCode = ClassfileSupport.insertAfterLastCall(load,
                "zombie/savefile/PlayerDB$IPlayerStore", "load", "(Lzombie/savefile/PlayerDB$PlayerData;)Z", b -> ClassfileSupport.mark(b, "playerRow"));
            loadCode = ClassfileSupport.chain(loadCode, ClassfileSupport.insertAfterLastCall(load,
                "zombie/characters/IsoPlayer", "load", "(Ljava/nio/ByteBuffer;I)V", b -> ClassfileSupport.mark(b, "playerBytes")));
            if (loadCode != null) {
                routes.add(ClassfileSupport.Route.of("loadPlayer", "(ILzombie/characters/IsoPlayer;)Z", MethodTransform.transformingCode(loadCode)));
            }
            return ClassfileSupport.routes(routes);
        }
    }
}
