package io.pzcore.patch.game.zombie.Lua;

import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchSteps;
import io.pzcore.patch.api.PatchTarget;
import java.util.List;

/** Target: {@code zombie/Lua/LuaEventManager}. Short-circuits OnLoadMapZones to fast Java loader (auto/opt-in). */
@PatchTarget(target = "zombie/Lua/LuaEventManager", early = true)
public final class LuaEventManagerPatch extends ClassPatch {
    public LuaEventManagerPatch() {
        super(List.of(
            PatchSteps.prependBoolGuard(
                "mapZonesFast",
                "triggerEvent", "(Ljava/lang/String;)V",
                "io/pzcore/hook/PzCoreMapZones", "handle", "(Ljava/lang/String;)Z"
            )
        ));
    }
}
