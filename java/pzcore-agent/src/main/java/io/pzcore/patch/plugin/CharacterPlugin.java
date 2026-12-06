package io.pzcore.patch.plugin;

import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchPlugin;
import io.pzcore.patch.game.zombie.characters.IsoGameCharacterPatch;
import io.pzcore.patch.game.zombie.characters.IsoPlayerPatch;
import io.pzcore.patch.game.zombie.characters.action.ActionGroupPatch;
import io.pzcore.patch.game.zombie.core.skinnedmodel.ModelManagerPatch;
import io.pzcore.patch.game.zombie.core.skinnedmodel.advancedanimation.AdvancedAnimatorPatch;
import io.pzcore.patch.game.zombie.core.skinnedmodel.advancedanimation.AnimationSetPatch;
import io.pzcore.patch.game.zombie.core.skinnedmodel.model.ModelPatch;
import io.pzcore.patch.game.zombie.iso.IsoMovingObjectPatch;

/** Player, character and model class patches. */
public final class CharacterPlugin implements PatchPlugin {
    @Override
    public String id() {
        return "character";
    }

    @Override
    public void build(PatchApp app) {
        app.add(new ActionGroupPatch())
            .add(new AnimationSetPatch())
            .add(new AdvancedAnimatorPatch())
            .add(new ModelManagerPatch())
            .add(new IsoMovingObjectPatch())
            .add(new IsoGameCharacterPatch())
            .add(new IsoPlayerPatch())
            .add(new ModelPatch());
    }
}
