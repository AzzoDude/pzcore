package io.pzcore.patch;

import io.pzcore.patch.api.PatchPlugin;
import io.pzcore.patch.plugin.AssetPlugin;
import io.pzcore.patch.plugin.CharacterPlugin;
import io.pzcore.patch.plugin.LoadingPlugin;
import io.pzcore.patch.plugin.LuaPlugin;
import io.pzcore.patch.plugin.ScriptingPlugin;
import io.pzcore.patch.plugin.ServerPlugin;
import io.pzcore.patch.plugin.WorldPlugin;
import java.util.List;

/**
 * Explicit plugin manifest. No jar scan, no annotation reflection, no runtime
 * override file. Adding a class patch is one line in a plugin.
 */
public final class PzCorePatches {
    private PzCorePatches() {}

    public static List<PatchPlugin> plugins() {
        return List.of(
            new CharacterPlugin(),
            new WorldPlugin(),
            new AssetPlugin(),
            new LuaPlugin(),
            new LoadingPlugin(),
            new ScriptingPlugin(),
            new ServerPlugin()
        );
    }
}
