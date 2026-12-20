package com.hengx.enigmaticcurio;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingHealEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 「血战沙场之证」：佩戴且物品开关开启时，禁止一切回血（禁疗）。
 *
 * <p>已废弃旧版「假血条」：不再压缩/锁定真实生命值，不拦截伤害、不接管死亡与复活。
 * 伤害、护甲、护盾、吸收（金心）、死亡全部走原版，只阻止「把当前生命写高」的路径：</p>
 * <ul>
 *   <li>{@link LivingHealEvent}：自然恢复、再生/瞬间治疗效果、金苹果等所有走 heal() 的治疗；</li>
 *   <li>{@code BloodbathSetHealthMixin}：绕过事件、直接调用 {@code setHealth(更高值)} 的回血；</li>
 *   <li>{@code BloodbathHealthDataMixin}：直接写同步血量数据（含 force 重载）的回血；</li>
 *   <li>玩家 tick 兜底：记录「禁疗锚点」（允许的最高生命值；受伤只会降低它），
 *       其它路径把生命写高时压回锚点。</li>
 * </ul>
 * <p>死亡/复活/切换维度后锚点重置；进入时若发现旧假血条遗留数据，会清理并把被压低的生命值恢复到最大生命。</p>
 */
public final class BerserkCharmHandler {
    public static final String NBT_LOCK_DISABLED = "enigmaticcurio:BloodbathLockDisabled";
    /** 禁疗锚点：允许的最高生命值。只在受伤/初始化时降低，回血不能抬高。 */
    private static final String TAG_CEILING = "enigmaticcurio:BloodbathHealCeiling";
    private static final String CHARM_ID = "enigmaticlegacy:berserk_charm";
    private static final float EPSILON = 1.0E-3F;
    private static Item charm;

    /** 旧假血条方案遗留的 NBT 键（仅用于迁移清理）。 */
    private static final String[] LEGACY_TAGS = {
        "bloodbath_fake", "bloodbath_grace_until", "bloodbath_grace_pending",
        "bloodbath_restore_lock_after_respawn"
    };

    /** 迁移旧数据时恢复生命值的旁路：此时不应被禁疗拦截。 */
    private static final ThreadLocal<Boolean> RESTORING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private BerserkCharmHandler() {}

    public static Item charmItem() {
        if (charm == null) charm = Superposition.item(CHARM_ID);
        return charm;
    }

    public static boolean isCharm(ItemStack stack) {
        Item item = charmItem();
        return stack != null && !stack.isEmpty() && item != null && stack.is(item);
    }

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

    /** 当前是否处于「禁止回血」状态：配置启用 + 佩戴 + 物品开关打开。 */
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

    /** 服务端存活玩家且禁疗开启。 */
    public static boolean isAntiHealActive(ServerPlayer player) {
        return player != null && player.isAlive() && !player.isDeadOrDying() && lockActive(player);
    }

    /**
     * 只拦截「把生命写高」的路径；扣血、死亡、出生/复活写入不受影响。
     * 写入值没有高于当前生命（含 NaN/相等）时一律放行。
     */
    public static boolean shouldBlockHealing(ServerPlayer player, float requested) {
        if (player == null || !Float.isFinite(requested)) return false;
        if (!(requested > player.getHealth() + EPSILON)) return false;
        if (RESTORING.get()) return false;
        return isAntiHealActive(player);
    }

    /** 切换开关/重新佩戴后清空锚点，下一次 tick 用当前生命重新锚定。 */
    public static void resetAnchor(ServerPlayer player) {
        if (player != null) player.getPersistentData().remove(TAG_CEILING);
    }

    /** 所有走 heal() 的治疗：自然恢复、再生/瞬间治疗效果、金苹果等。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onLivingHeal(LivingHealEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (!(event.getAmount() > 0.0F)) return;
        if (!isAntiHealActive(player)) return;
        event.setAmount(0.0F);
        event.setCanceled(true);
    }

    /**
     * 每 tick：清理旧假血条遗留数据；维护禁疗锚点并压回任何绕过 Mixin/事件的回血。
     * 写入锚点永远是「向下写」（health 高于 ceiling 才压回），因此不会被自己的 Mixin 拦截。
     */
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof ServerPlayer player)) return;
        cleanLegacy(player);

        if (!player.isAlive() || player.isDeadOrDying() || !lockActive(player)) {
            player.getPersistentData().remove(TAG_CEILING);
            return;
        }
        CompoundTag tag = player.getPersistentData();
        float health = player.getHealth();
        if (!Float.isFinite(health) || health <= 0.0F) {
            tag.remove(TAG_CEILING);
            return;
        }
        if (!tag.contains(TAG_CEILING)) {
            tag.putFloat(TAG_CEILING, health);
            return;
        }
        float ceiling = tag.getFloat(TAG_CEILING);
        if (!Float.isFinite(ceiling) || ceiling <= 0.0F) {
            tag.putFloat(TAG_CEILING, health);
            return;
        }
        if (health > ceiling + EPSILON) {
            // 兜底：绕过 Mixin/事件的直接写入，压回受伤后的最高生命
            player.setHealth(ceiling);
        } else if (health < ceiling) {
            // 受伤后永久降低锚点，之后不能靠治疗补回
            tag.putFloat(TAG_CEILING, health);
        }
    }

    /** 旧假血条数据迁移：清理旧键；若曾被压血，把生命恢复到最大生命（只做一次）。 */
    private static void cleanLegacy(ServerPlayer player) {
        CompoundTag tag = player.getPersistentData();
        boolean hadFake = tag.contains("bloodbath_fake");
        if (!hadFake && !tag.contains("bloodbath_grace_until")
                && !tag.contains("bloodbath_grace_pending")
                && !tag.contains("bloodbath_restore_lock_after_respawn")) {
            return;
        }
        for (String key : LEGACY_TAGS) tag.remove(key);
        tag.remove(TAG_CEILING);
        if (hadFake && player.isAlive() && !player.isDeadOrDying()) {
            RESTORING.set(Boolean.TRUE);
            try {
                player.setHealth(player.getMaxHealth());
            } finally {
                RESTORING.set(Boolean.FALSE);
            }
        }
    }

    /** 死亡克隆：新实体从干净锚点开始（复活后由第一个 tick 用复活后的生命值重新锚定）。 */
    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            player.getPersistentData().remove(TAG_CEILING);
        }
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!event.isEndConquered() && event.getEntity() instanceof ServerPlayer player) {
            player.getPersistentData().remove(TAG_CEILING);
        }
    }
}
