package io.pzcore.patch.plugin;

import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchPlugin;
import io.pzcore.patch.game.zombie.scripting.ScriptManagerPatch;
import io.pzcore.patch.game.zombie.scripting.ScriptParserPatch;

/** Script parsing and checksum class patches. */
public final class ScriptingPlugin implements PatchPlugin {
    @Override
    public String id() {
        return "scripting";
    }

    @Override
    public void build(PatchApp app) {
        app.add(new ScriptManagerPatch())
            .add(new ScriptParserPatch());
    }
}
