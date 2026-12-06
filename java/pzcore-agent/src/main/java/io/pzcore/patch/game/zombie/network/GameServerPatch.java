package io.pzcore.patch.game.zombie.network;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchContext;
import io.pzcore.patch.api.PatchStep;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.util.List;

/**
 * Target: {@code zombie/network/GameServer}.
 *
 * Replaces the blocking {@code PortMapper.discover()} call in {@code main}
 * with a bounded-timeout wrapper. Without a UPnP gateway the native discovery
 * blocks for ~11 seconds before boot continues.
 */
public final class GameServerPatch extends ClassPatch {
    private static final String TARGET = "zombie/network/GameServer";
    private static final String MAIN_DESC = "([Ljava/lang/String;)V";

    public GameServerPatch() {
        super(TARGET, false, List.of(new Step()));
    }

    private static final class Step implements PatchStep {
        @Override
        public String id() {
            return "gameServerUpnp";
        }

        @Override
        public ClassTransform transform(PatchContext context, ClassModel model) {
            var main = ClassfileSupport.method(model, "main", MAIN_DESC);
            if (main == null
                || ClassfileSupport.hasCall(
                    main, "io/pzcore/warm/PzCoreUpnp", "discoverWithTimeout"
                )
                || !ClassfileSupport.hasCall(
                    main, "zombie/core/znet/PortMapper", "discover"
                )) {
                return null;
            }

            return ClassfileSupport.method(
                "main", MAIN_DESC,
                MethodTransform.transformingCode(ClassfileSupport.replaceCall(
                    call -> "zombie/core/znet/PortMapper".equals(
                            call.owner().asInternalName()
                        )
                        && "discover".equals(call.name().stringValue())
                        && "()Z".equals(call.typeSymbol().descriptorString()),
                    builder -> ClassfileSupport.staticCall(
                        builder, "io/pzcore/warm/PzCoreUpnp",
                        "discoverWithTimeout", "()Z"
                    )
                ))
            );
        }
    }
}
