package io.pzcore.patch.plugin;

import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchPlugin;
import io.pzcore.patch.game.zombie.Lua.LuaEventManagerPatch;
import io.pzcore.patch.game.zombie.Lua.LuaManagerPatch;
import io.pzcore.patch.game.zombie.ZomboidFileSystemPatch;
import io.pzcore.patch.game.zombie.modding.ActiveModsPatch;

/** Lua scan/cache and mod-loading class patches. */
public final class LuaPlugin implements PatchPlugin {
    @Override
    public String id() {
        return "lua";
    }

    @Override
    public void build(PatchApp app) {
        app.add(new ActiveModsPatch())
            .add(new LuaManagerPatch())
            .add(new ZomboidFileSystemPatch())
            .add(new LuaEventManagerPatch());
    }
}
