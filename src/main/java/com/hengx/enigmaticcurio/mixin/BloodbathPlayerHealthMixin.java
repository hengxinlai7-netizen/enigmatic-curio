package com.hengx.enigmaticcurio.mixin;

import net.minecraft.world.entity.player.Player;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import com.hengx.enigmaticcurio.BerserkCharmHandler;
import com.hengx.enigmaticcurio.BloodbathPlayerHealthAccess;

/**
 * Internal health changes are made by Player itself. This keeps the call site
 * player-owned for mods which distinguish direct player writes from external setters.
 */
@Mixin(Player.class)
public abstract class BloodbathPlayerHealthMixin implements BloodbathPlayerHealthAccess {

    @Unique
    @Override
    public void enigmaticcurio$writeBloodbathHealth(float health) {
        BerserkCharmHandler.beginInternalHealthWrite();
        try {
            ((Player) (Object) this).setHealth(health);
        }
        finally {
            BerserkCharmHandler.endInternalHealthWrite();
        }
    }
}
