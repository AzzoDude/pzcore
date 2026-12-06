package io.pzcore.patch.game.zombie.network;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.ClassfileSupport;
import io.pzcore.patch.api.PatchSteps;
import io.pzcore.patch.api.PatchTarget;
import java.util.List;

/** Replaces blocking PortMapper.discover() in GameServer.main with bounded-timeout wrapper. */
@PatchTarget(target = "zombie/network/GameServer")
public final class GameServerPatch extends ClassPatch {
    public GameServerPatch() {
        super(List.of(PatchSteps.replaceCall(
            "gameServerUpnp",
            "main", "([Ljava/lang/String;)V",
            "io/pzcore/warm/PzCoreUpnp", "discoverWithTimeout",
            call -> "zombie/core/znet/PortMapper".equals(call.owner().asInternalName())
                && "discover".equals(call.name().stringValue())
                && "()Z".equals(call.typeSymbol().descriptorString()),
            b -> ClassfileSupport.staticCall(b, "io/pzcore/warm/PzCoreUpnp", "discoverWithTimeout", "()Z")
        )));
    }
}
