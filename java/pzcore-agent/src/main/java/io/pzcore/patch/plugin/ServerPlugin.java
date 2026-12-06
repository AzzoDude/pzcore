package io.pzcore.patch.plugin;

import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchPlugin;
import io.pzcore.patch.game.zombie.network.GameServerPatch;

/** Dedicated-server class patches. */
public final class ServerPlugin implements PatchPlugin {
    @Override
    public String id() {
        return "server";
    }

    @Override
    public void build(PatchApp app) {
        app.add(new GameServerPatch());
    }
}
