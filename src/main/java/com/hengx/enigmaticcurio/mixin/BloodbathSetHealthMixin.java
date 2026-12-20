package com.hengx.enigmaticcurio.mixin;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.server.level.ServerPlayer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.hengx.enigmaticcurio.BerserkCharmHandler;

/** Catch direct setHealth healing from mods that bypass LivingHealEvent (only blocks increases). */
@Mixin(LivingEntity.class)
public abstract class BloodbathSetHealthMixin {

    @Inject(method = "m_21153_", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void enigmaticcurio$blockHealingWrite(float requested, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player
                && BerserkCharmHandler.shouldBlockHealing(player, requested)) {
            ci.cancel();
        }
    }
}
