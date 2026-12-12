package com.hengx.enigmaticcurio.mixin;

import com.hengx.enigmaticcurio.BerserkCharmHandler;
import com.hengx.enigmaticcurio.BloodbathHealthKey;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Covers both set(accessor,value) and the force-update overload (which the former delegates to). */
@Mixin(SynchedEntityData.class)
public abstract class BloodbathHealthDataMixin {
    @org.spongepowered.asm.mixin.Unique private Entity enigmaticcurio$owner;

    @Inject(method = "<init>", at = @At("RETURN"), require = 1)
    private void enigmaticcurio$rememberOwner(Entity owner, CallbackInfo ci) {
        enigmaticcurio$owner = owner;
    }

    @Inject(method = "m_276349_", at = @At("HEAD"), cancellable = true, remap = false, require = 1)
    private <T> void enigmaticcurio$guardHealthData(EntityDataAccessor<T> key, T value,
                                                   boolean force, CallbackInfo ci) {
        // Most entity updates leave at this first branch without looking at Curios or NBT.
        if (enigmaticcurio$owner instanceof ServerPlayer player
                && key == BloodbathHealthKey.enigmaticcurio$healthAccessor()
                && BerserkCharmHandler.shouldInterceptExternalHealthWrite(player)) {
            ci.cancel();
            BerserkCharmHandler.setHealthFromBloodbath(player, BerserkCharmHandler.fakeHealth(player));
        }
    }
}
