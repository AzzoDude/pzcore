package io.pzcore.patch.game.zombie.network;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.InvokeRef;
import io.pzcore.patch.api.PatchSteps;
import io.pzcore.patch.api.PatchTarget;
import java.util.List;

/** Replaces blocking PortMapper.discover() in GameServer.main with a bounded-timeout wrapper. */
@PatchTarget(target = "zombie/network/GameServer")
public final class GameServerPatch extends ClassPatch {
    private static final InvokeRef PORT_MAPPER_DISCOVER =
        InvokeRef.of("zombie/core/znet/PortMapper", "discover", "()Z");
    private static final InvokeRef DISCOVER_WITH_TIMEOUT =
        InvokeRef.of("io/pzcore/warm/PzCoreUpnp", "discoverWithTimeout", "()Z");

    public GameServerPatch() {
        super(List.of(PatchSteps.replaceCall(
            "gameServerUpnp",
            "main", "([Ljava/lang/String;)V",
            PORT_MAPPER_DISCOVER,
            DISCOVER_WITH_TIMEOUT
        )));
    }
}
