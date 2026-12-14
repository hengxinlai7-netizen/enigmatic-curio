package com.hengx.enigmaticcurio;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingHealEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Bloodbath fake health: normal armor, enchantment and absorption mitigation happen first;
 * the final overflow damage is then charged to non-healable fake health.
 * Healing and direct synchronized health writes are guarded at their entry points.
 * Damage synchronizes immediately. An idle player is checked only once per second.
 */
public final class BerserkCharmHandler {
    public static final String NBT_LOCK_DISABLED = "enigmaticcurio:BloodbathLockDisabled";
    private static final String TAG_FAKE = "bloodbath_fake";
    private static final String TAG_GRACE_UNTIL = "bloodbath_grace_until";
    private static final String TAG_GRACE_PENDING = "bloodbath_grace_pending";
    public static final float MIN_LOCK_VALUE = 0.5F;
    public static final int RESPAWN_GRACE_TICKS = 20;
    /** Retained public constant; the old implicit 100-tick bypass is removed. */
    public static final int GRACE_TICKS = RESPAWN_GRACE_TICKS;
    private static final String CHARM_ID = "enigmaticlegacy:berserk_charm";
    private static Item charm;
    private static final ThreadLocal<Integer> INTERNAL_DEPTH = ThreadLocal.withInitial(() -> 0);

    private BerserkCharmHandler() {}

    public static Item charmItem() {
        if (charm == null) charm = Superposition.item(CHARM_ID);
        return charm;
    }

    public static boolean isCharm(ItemStack stack) {
        Item item = charmItem();
        return stack != null && !stack.isEmpty() && item != null && stack.is(item);
    }

    /** Tooltip fallback (20 maximum health). Actual calculations always use the player. */
    public static float lockValue() { return BloodbathConfig.limit(20.0F); }
    public static float lockValue(ServerPlayer player) { return BloodbathConfig.limit(player.getMaxHealth()); }

    public static boolean isLockOff(ItemStack stack) {
        CompoundTag tag = stack == null ? null : stack.getTag();
        return tag != null && tag.getBoolean(NBT_LOCK_DISABLED);
    }

    public static void setLockOff(ItemStack stack, boolean off) {
        if (stack == null || stack.isEmpty()) return;
        if (off) {
            stack.getOrCreateTag().putBoolean(NBT_LOCK_DISABLED, true);
        } else if (stack.hasTag()) {
            stack.getTag().remove(NBT_LOCK_DISABLED);
            if (stack.getTag().isEmpty()) stack.setTag(null);
        }
    }

    /** Query one Curios stack instead of hasCurio + getCurioStack (two reflective scans). */
    public static boolean lockActive(Player player) {
        try {
            if (player == null || !CurioConfig.BLOODBATH_ENABLED.get()) return false;
            Item item = charmItem();
            if (item == null) return false;
            ItemStack worn = Superposition.getCurioStack(player, item);
            return !worn.isEmpty() && !isLockOff(worn);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    public static boolean hasFakeHealth(ServerPlayer player) {
        return player.getPersistentData().contains(TAG_FAKE);
    }

    /** Explicit respawn deadline, not player.tickCount < 100. */
    public static boolean inGrace(ServerPlayer player) {
        return player.level().getGameTime() < player.getPersistentData().getLong(TAG_GRACE_UNTIL);
    }

    public static void markGrace(ServerPlayer player, int ticks) {
        CompoundTag tag = player.getPersistentData();
        tag.putLong(TAG_GRACE_UNTIL, player.level().getGameTime() + Math.max(1, ticks));
        tag.putBoolean(TAG_GRACE_PENDING, true);
    }

    public static void safeRespawn(ServerPlayer player) {
        if (!lockActive(player) && !hasFakeHealth(player)) return;
        markGrace(player, RESPAWN_GRACE_TICKS);
        player.getPersistentData().putFloat(TAG_FAKE, lockValue(player));
        setHealthFromBloodbath(player, player.getMaxHealth());
    }

    public static boolean barActive(ServerPlayer player) {
        return player != null && player.isAlive() && !player.isDeadOrDying()
                && !inGrace(player) && lockActive(player);
    }

    public static float fakeHealth(ServerPlayer player) {
        CompoundTag tag = player.getPersistentData();
        float cap = lockValue(player);
        if (!tag.contains(TAG_FAKE)) tag.putFloat(TAG_FAKE, cap);
        float stored = tag.getFloat(TAG_FAKE);
        float value = Float.isFinite(stored) ? Math.max(0, Math.min(cap, stored)) : cap;
        if (value != stored) tag.putFloat(TAG_FAKE, value);
        return value;
    }

    public static void setFakeHealth(ServerPlayer player, float value) {
        player.getPersistentData().putFloat(TAG_FAKE, Math.max(0.0F, Math.min(lockValue(player), value)));
        if (!inGrace(player)) setHealthFromBloodbath(player, fakeHealth(player));
    }

    public static void resetFakeHealth(ServerPlayer player) { resetFakeHealth(player, lockValue(player)); }
    public static void resetFakeHealth(ServerPlayer player, float value) {
        float cap = lockValue(player);
        player.getPersistentData().putFloat(TAG_FAKE, Math.min(cap, Math.max(MIN_LOCK_VALUE, value)));
        if (player.isAlive() && lockActive(player)) {
            setHealthFromBloodbath(player, inGrace(player) ? player.getMaxHealth() : fakeHealth(player));
        }
    }

    /** Reapply the stored virtual bar after enabling it; toggling never restores lost fake health. */
    public static void reapplyFakeHealth(ServerPlayer player) {
        if (player == null || !player.isAlive() || !lockActive(player)) {
            return;
        }
        float fake = fakeHealth(player);
        if (inGrace(player)) {
            setHealthFromBloodbath(player, player.getMaxHealth());
        } else if (fake <= 0.0F) {
            killLocked(player);
        } else {
            setHealthFromBloodbath(player, fake);
        }
    }

    public static void beginInternalHealthWrite() { INTERNAL_DEPTH.set(INTERNAL_DEPTH.get() + 1); }
    public static void endInternalHealthWrite() {
        int next = INTERNAL_DEPTH.get() - 1;
        if (next <= 0) INTERNAL_DEPTH.remove(); else INTERNAL_DEPTH.set(next);
    }

    /** The actual setter runs in the method merged into Player, not in this handler. */
    public static void setHealthFromBloodbath(ServerPlayer player, float value) {
        float safe = Math.max(0.0F, Math.min(player.getMaxHealth(), value));
        ((BloodbathPlayerHealthAccess) player).enigmaticcurio$writeBloodbathHealth(safe);
    }

    /** LivingEntity#setHealth mixin 调用：拦住外部对真血的直接写入。 */
    public static boolean shouldInterceptExternalHealthWrite(ServerPlayer player) {
        return player != null && shouldInterceptSetHealth(true, barActive(player), INTERNAL_DEPTH.get() > 0);
    }

    static boolean shouldInterceptSetHealth(boolean serverPlayer, boolean active, boolean internalWrite) {
        return serverPlayer && active && !internalWrite;
    }

    /** A once-per-second fallback for direct raw data writes; normal changes sync immediately. */
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof ServerPlayer player)) return;
        CompoundTag tag = player.getPersistentData();
        boolean pending = tag.getBoolean(TAG_GRACE_PENDING);
        if (pending && !inGrace(player)) {
            tag.remove(TAG_GRACE_PENDING);
        } else if (!pending && player.tickCount % 20 != 0) {
            return;
        } else if (pending && inGrace(player)) {
            return;
        }
        if (!barActive(player)) return;
        float fake = fakeHealth(player);
        if (fake <= 0) killLocked(player);
        else if (Math.abs(player.getHealth() - fake) > 1.0E-3F) setHealthFromBloodbath(player, fake);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingAttack(LivingAttackEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && inGrace(player) && lockActive(player)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLivingDamage(LivingDamageEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (event.isCanceled()) return;
        if (inGrace(player) && lockActive(player)) {
            event.setAmount(0); event.setCanceled(true); return;
        }
        if (!barActive(player)) return;
        float amount = event.getAmount();
        if (!(amount > 0) || !Float.isFinite(amount)) return;
        event.setAmount(0); event.setCanceled(true);
        float before = fakeHealth(player);
        boolean fatal = BloodbathDamage.isFatal(before, amount);
        setFakeHealth(player, BloodbathDamage.after(before, amount));
        if (fatal) killLocked(player);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onLivingHeal(LivingHealEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && event.getAmount() > 0 && barActive(player)) {
            event.setAmount(0); event.setCanceled(true);
        }
    }

    private static void killLocked(ServerPlayer player) {
        setHealthFromBloodbath(player, 0);
        player.die(player.damageSources().genericKill());
        // Only reset fake NBT; never resurrect or write positive health onto a dead body.
        player.getPersistentData().putFloat(TAG_FAKE, lockValue(player));
    }

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        if (event.isWasDeath() && event.getEntity() instanceof ServerPlayer player) {
            // Curios may not yet be attached; the post-respawn event does the actual reset.
            if (event.getOriginal().getPersistentData().contains(TAG_FAKE))
                player.getPersistentData().putFloat(TAG_FAKE, lockValue(player));
        }
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!event.isEndConquered() && event.getEntity() instanceof ServerPlayer player) safeRespawn(player);
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && lockActive(player)) {
            // Repair an inherited 0/dead fake bar without refilling an active fake bar every tick.
            if (hasFakeHealth(player) && player.getPersistentData().getFloat(TAG_FAKE) <= 0) safeRespawn(player);
            else {
                float fake = fakeHealth(player);
                if (fake <= 0.0F) {
                    safeRespawn(player);
                } else {
                    setHealthFromBloodbath(player, fake);
                }
            }
        }
    }

    @SubscribeEvent
    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && lockActive(player)) {
            // Same player, possibly a different gameTime: old respawn deadline must not extend protection.
            player.getPersistentData().remove(TAG_GRACE_UNTIL);
            player.getPersistentData().remove(TAG_GRACE_PENDING);
            setHealthFromBloodbath(player, fakeHealth(player));
        }
    }
}
