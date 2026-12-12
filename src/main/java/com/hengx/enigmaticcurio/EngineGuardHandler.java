package com.hengx.enigmaticcurio;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 神秘遗物扩展:「失落引擎」({@code enigmaticaddons:lost_engine})的雷击惩罚拦截。
 *
 * <h2>扩展的惩罚到底是什么(反编译 {@code enigmaticaddons-1.2.5} 的 {@code AddonEventHandler#onEntityDamage})</h2>
 * <p>它是挂在 <b>{@code LivingDamageEvent}</b> 上的,判据是<b>受伤者是玩家</b> +
 * {@code hasCurio(LOST_ENGINE)} + {@code DamageSource.is(DamageTypeTags.IS_LIGHTNING)}
 * (字节码:{@code DamageTypeTags.f_268725_} = {@code IS_LIGHTNING},已用官方映射核对)。命中后它做三件事:</p>
 * <ol>
 *   <li>遍历玩家背包里每一件护甲,按 {@code maxDamage * (护甲 1.0 / 其它 1.4)} 直接扣耐久 → <b>整套装备毁掉</b>
 *       (还顺手删掉不可破坏标签);</li>
 *   <li>通过 Curios API 把佩戴的饰品也按同样比例毁掉 → <b>饰品全毁</b>;</li>
 *   <li>{@code setAmount(amount * (4 + rand(4)) + getMaxHealth())} → <b>必死</b>。</li>
 * </ol>
 *
 * <h2>我们怎么拦(与主模组 {@code EngineDamageGuard} 一致)</h2>
 * <p>在**最早**的一层 {@link LivingAttackEvent} 就把这次闪电攻击取消掉(佩戴引擎的玩家),
 * 于是 {@code LivingHurtEvent}/{@code LivingDamageEvent} 根本不会触发,扩展那段改写没有任何机会跑,
 * 护甲/饰品自然不会掉耐久;再在 {@link LivingDamageEvent} 兜一层(HIGHEST),防止有别的路径绕开
 * LivingAttack 直接进 Damage。</p>
 *
 * <p>只取消佩戴者自身受到的闪电伤害，不拦截雷电实体，以免干扰附近玩家的引雷、转化与其他雷击机制。</p>
 *
 * <h2>日志</h2>
 * <p>日志记录拦截到的闪电伤害(不受 {@code debugLog} 门控,带 3 秒节流)。</p>
 */
public final class EngineGuardHandler {

    private static final String ENGINE_ID = "enigmaticaddons:lost_engine";

    /** 诊断日志节流(毫秒)。 */
    private static final long WARN_INTERVAL_MS = 3000L;

    private static final Map<String, Long> LAST_WARN = new HashMap<>();

    private static Item engine;

    private EngineGuardHandler() {
    }

    private static Item engineItem() {
        try {
            if (engine == null) {
                engine = Superposition.item(ENGINE_ID);
            }
            return engine;
        }
        catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static boolean enabled() {
        try {
            return CurioConfig.ENGINE_GUARD.get();
        }
        catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 真正的防护:闪电伤害事件

    /** 佩戴失落引擎的玩家受到闪电伤害时,尽早取消。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingAttack(LivingAttackEvent event) {
        try {
            if (!isEngineLightning(event.getSource(), event.getEntity())) {
                return;
            }
            event.setCanceled(true);
            warnThrottled("attack",
                "[失落引擎] 已取消佩戴者 {} 受到的闪电攻击(伤害={},来源={}) —— 惩罚不生效",
                event.getEntity().getName().getString(), event.getAmount(), event.getSource().getMsgId());
        }
        catch (RuntimeException | LinkageError ignored) {
            // 失败放行:按原版结算(绝不能因为守卫自身出错而误伤别的伤害)
        }
    }

    /** 兜底:万一有路径绕开 {@link LivingAttackEvent},在 Damage 层较早取消闪电伤害。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingDamage(LivingDamageEvent event) {
        try {
            if (!isEngineLightning(event.getSource(), event.getEntity())) {
                return;
            }
            event.setCanceled(true);
            event.setAmount(0.0F);
            warnThrottled("damage", "[失落引擎] 已把佩戴者 {} 的闪电伤害清零(来源={}) —— 惩罚不生效",
                event.getEntity().getName().getString(), event.getSource().getMsgId());
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    /** 这次伤害是不是"佩戴失落引擎的玩家被闪电打"。 */
    private static boolean isEngineLightning(DamageSource source, Entity entity) {
        if (!enabled() || source == null || !(entity instanceof Player player)) {
            return false;
        }
        if (!source.is(DamageTypeTags.IS_LIGHTNING)) {
            return false;
        }
        Item item = engineItem();
        return item != null && wearingEngine(player, item);
    }

    // ------------------------------------------------------------------ 工具

    /** 是否佩戴失落引擎；背包和手持物品不启用守卫。 */
    private static boolean wearingEngine(Player player, Item item) {
        try {
            return Superposition.hasCurio(player, item);
        }
        catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 不受 {@code debugLog} 门控的诊断日志,同一个 key 3 秒内只打一次。 */
    private static void warnThrottled(String key, String format, Object... args) {
        try {
            long now = System.currentTimeMillis();
            Long last = LAST_WARN.get(key);
            if (last != null && now - last < WARN_INTERVAL_MS) {
                return;
            }
            LAST_WARN.put(key, now);
            DebugLog.warn(format, args);
        }
        catch (RuntimeException | LinkageError ignored) {
            // 日志本身绝不能出错
        }
    }
}
