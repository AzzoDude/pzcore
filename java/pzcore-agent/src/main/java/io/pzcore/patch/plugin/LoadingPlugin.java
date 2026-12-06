package io.pzcore.patch.plugin;

import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchPlugin;
import io.pzcore.patch.game.zombie.gameStates.GameLoadingStateInner1Patch;
import io.pzcore.patch.game.zombie.gameStates.GameLoadingStatePatch;
import io.pzcore.patch.game.zombie.gameStates.LoadingQueueStatePatch;
import io.pzcore.patch.game.zombie.gameStates.MainScreenStatePatch;
import io.pzcore.patch.game.zombie.gameStates.TISLogoStatePatch;
import io.pzcore.patch.game.zombie.savefile.PlayerDBPatch;
import java.util.List;

/** Loading-screen, menu and save-loading class patches. */
public final class LoadingPlugin implements PatchPlugin {
    @Override
    public String id() {
        return "loading";
    }

    @Override
    public List<Class<? extends PatchPlugin>> after() {
        // Load hooks retransform world classes, so world patches go first.
        return List.of(WorldPlugin.class);
    }

    @Override
    public void build(PatchApp app) {
        app.add(new GameLoadingStatePatch())
            .add(new GameLoadingStateInner1Patch())
            .add(new LoadingQueueStatePatch())
            .add(new TISLogoStatePatch())
            .add(new MainScreenStatePatch())
            .add(new PlayerDBPatch());
    }
}
