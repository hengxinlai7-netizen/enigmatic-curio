package com.hengx.enigmaticcurio.mixin;

import com.hengx.enigmaticcurio.XpScrollCapHandler;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Guards the legacy ExperienceHelper path that constructs, but does not post, XpChange.
 * Registered in the primary mixin config so positive awards through this helper share
 * the same cap as ordinary Forge XP changes.
 */
@Mixin(value = com.aizistral.enigmaticlegacy.helpers.ExperienceHelper.class, remap = false)
public abstract class ExperienceHelperXpCapMixin {
    private static final ThreadLocal<Boolean> IN_XP_CAP = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @ModifyVariable(
        method = "addPlayerXP(Lnet/minecraft/world/entity/player/Player;I)V",
        at = @At("HEAD"),
        argsOnly = true,
        ordinal = 0,
        remap = false,
        require = 1
    )
    private static int enigmaticcurio$clampPositiveAward(int amount, Player player) {
        if (amount <= 0 || Boolean.TRUE.equals(IN_XP_CAP.get())) {
            return amount;
        }
        IN_XP_CAP.set(Boolean.TRUE);
        try {
            return XpScrollCapHandler.clampAward(player, amount);
        }
        catch (RuntimeException | LinkageError ignored) {
            return amount;
        }
        finally {
            IN_XP_CAP.remove();
        }
    }
}
