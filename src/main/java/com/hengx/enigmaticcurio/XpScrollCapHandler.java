package com.hengx.enigmaticcurio;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingExperienceDropEvent;
import net.minecraftforge.event.entity.player.PlayerXpEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.type.capability.ICuriosItemHandler;
import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;
import top.theillusivec4.curios.api.type.inventory.IDynamicStackHandler;

/**
 * 神秘遗物扩展:无知诅咒卷轴({@code enigmaticaddons:cursed_xp_scroll})—— 防止经验溢出报废。
 *
 * <h2>根因(为什么之前那版无效)</h2>
 * 原来只挂了 {@link LivingExperienceDropEvent}(<b>生物掉落</b>经验),而溢出的真实来源是
 * <b>玩家自己直接获得经验</b>:扩展的卷轴在"取回"时走
 * {@code Player#giveExperiencePoints(int)} / 附魔、烧炼等也直接加 {@code totalExperience},
 * 根本不经过掉落事件。所以那条拦截从来没被调用过。
 *
 * <h2>经验夹限路径</h2>
 * <ol>
 *   <li><b>{@link PlayerXpEvent.XpChange}</b>:夹限普通 Forge 经验变更事件；</li>
 *   <li><b>{@code ExperienceHelper.addPlayerXP}</b>:扩展兑换路径虽然构造 {@code XpChange},却不发布事件，
 *       由独立的 {@code ExperienceHelperXpCapMixin} 在方法入口夹限正向经验；</li>
 *   <li><b>每 20 tick 的兜底扫描</b>({@link #onTick}):校正玩家经验范围并扫描身上(背包/副手/Curios)卷轴的
 *       {@code XPStored}，用于修复已有溢出状态；</li>
 *   <li><b>{@link LivingExperienceDropEvent}</b>:保留掉落经验上限。</li>
 * </ol>
 * 卷轴自身 {@code XPStored} 的上限取 {@code 1_000_000_000}(留出安全余量):
 * 卷轴自己还会继续计数,夹在 int 上限更容易被下一次写入顶爆。
 */
public final class XpScrollCapHandler {

    private static final String SCROLL_ID = "enigmaticaddons:cursed_xp_scroll";

    /** 经验绝对值上限。 */
    private static final int CAP = Integer.MAX_VALUE - 1;

    /** 卷轴自身 {@code XPStored} 的上限(留出安全余量)。 */
    private static final int SCROLL_CAP = 1_000_000_000;

    /** 卷轴存经验的 NBT 键(反编译 {@code CursedXPScroll} 确认)。 */
    private static final String NBT_KEY = "XPStored";

    private static Item scroll;

    private XpScrollCapHandler() {
    }

    // ------------------------------------------------------------------ ① 主拦截:XpChange

    /**
     * 玩家获得经验的必经点。只夹"正向"数值,扣经验(负数)一律不动。
     *
     * <p>条件与旧实现一致:卷轴装在 Curios 槽里,或(作为兼容)带在背包/副手上。</p>
     */
    @SubscribeEvent
    public static void onXpChange(PlayerXpEvent.XpChange event) {
        try {
            Player player = event.getEntity();
            int amount = event.getAmount();
            int clamped = clampAward(player, amount);
            if (clamped != amount) {
                event.setAmount(clamped);
                DebugLog.info("[卷轴] 本次经验 {} -> {}(单次上限 {} / 总量上限 {})",
                    amount, clamped, CurioConfig.XP_SCROLL_CAP_VALUE.get(), CAP);
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    /**
     * XPChange 事件和 ExperienceHelper.addPlayerXP 的共享策略判定。
     * 只读配置、玩家状态与物品栏，不发布事件，也不修改玩家或卷轴状态。
     */
    public static boolean shouldClampAward(Player player, int amount) {
        try {
            return amount > 0 && player != null && !player.level().isClientSide
                && CurioConfig.XP_SCROLL_CAP.get() && carrying(player);
        }
        catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * 按单次配置上限和当前总经验剩余空间夹限正向经验。
     * 负数/零原样返回；本方法不产生副作用，可从目标 helper 的 Mixin 安全调用。
     */
    public static int clampAward(int amount, int currentTotalExperience, int configuredCap) {
        if (amount <= 0) {
            return amount;
        }
        long current = Math.max(0L, (long) currentTotalExperience);
        long room = Math.max(0L, (long) CAP - current);
        long perAward = Math.max(0L, (long) configuredCap);
        return (int) Math.min((long) amount, Math.min(perAward, room));
    }

    /**
     * 对携带卷轴的服务器玩家应用共享夹限策略；不调用 ExperienceHelper，避免递归。
     */
    public static int clampAward(Player player, int amount) {
        if (!shouldClampAward(player, amount)) {
            return amount;
        }
        try {
            return clampAward(amount, player.totalExperience, CurioConfig.XP_SCROLL_CAP_VALUE.get());
        }
        catch (RuntimeException | LinkageError ignored) {
            return amount;
        }
    }

    // ------------------------------------------------------------------ ② 兜底:每 20 tick 夹一次

    @SubscribeEvent
    public static void onTick(LivingEvent.LivingTickEvent event) {
        try {
            if (!CurioConfig.XP_SCROLL_CAP.get()) {
                return;
            }
            if (!(event.getEntity() instanceof Player player) || player.level().isClientSide) {
                return;
            }
            if (player.tickCount % 20 != 0) {
                return;
            }
            if (player.totalExperience < 0) {
                player.totalExperience = 0;
            }
            else if (player.totalExperience > CAP) {
                player.totalExperience = CAP;
            }
            if (player.experienceLevel < 0) {
                player.experienceLevel = 0;
                player.experienceProgress = 0.0F;
            }
            else if (player.experienceLevel > CAP) {
                player.experienceLevel = CAP;
            }
            clampScrolls(player);
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    /** 扫 Curios 槽 / 背包 / 副手里的卷轴,把已经溢出的 {@code XPStored} 拉回安全上限。 */
    private static void clampScrolls(Player player) {
        try {
            LazyOptional<ICuriosItemHandler> optional = CuriosApi.getCuriosInventory(player);
            if (optional.isPresent()) {
                ICuriosItemHandler handler = optional.orElseThrow(IllegalStateException::new);
                for (ICurioStacksHandler stacks : handler.getCurios().values()) {
                    clampCurioStacks(stacks);
                }
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // Curios inventory unavailable; continue clamping ordinary inventory below.
        }
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            clampScroll(player.getInventory().getItem(i));
        }
        clampScroll(player.getOffhandItem());
    }

    private static void clampCurioStacks(ICurioStacksHandler stacks) {
        try {
            IDynamicStackHandler inventory = stacks.getStacks();
            for (int i = 0; i < inventory.getSlots(); i++) {
                clampScroll(inventory.getStackInSlot(i));
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    private static void clampScroll(ItemStack stack) {
        try {
            if (stack == null || stack.isEmpty() || !isScroll(stack)) {
                return;
            }
            CompoundTag tag = stack.getTag();
            if (tag == null || !tag.contains(NBT_KEY)) {
                return;
            }
            int stored = tag.getInt(NBT_KEY);
            if (stored > SCROLL_CAP) {
                tag.putInt(NBT_KEY, SCROLL_CAP);
            }
            else if (stored < 0) {
                tag.putInt(NBT_KEY, SCROLL_CAP);   // 已溢出 → 拉回安全上限
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    // ------------------------------------------------------------------ ③ 兜底:旧的掉落事件拦截

    @SubscribeEvent
    public static void onXpDrop(LivingExperienceDropEvent event) {
        try {
            if (!CurioConfig.XP_SCROLL_CAP.get()) {
                return;
            }
            Player player = event.getAttackingPlayer();
            if (player == null) {
                return;
            }
            if (!carrying(player)) {
                return;
            }
            int cap = CurioConfig.XP_SCROLL_CAP_VALUE.get();
            if (event.getDroppedExperience() > cap) {
                event.setDroppedExperience(cap);
                DebugLog.info("[卷轴] 掉落经验夹到上限 {}", cap);
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    // ------------------------------------------------------------------ 公共判定

    /** 卷轴物品(取不到时为 null)。 */
    private static Item scrollItem() {
        if (scroll == null) {
            scroll = Superposition.item(SCROLL_ID);
        }
        return scroll;
    }

    private static boolean isScroll(ItemStack stack) {
        Item item = scrollItem();
        return item != null && stack != null && !stack.isEmpty() && stack.is(item);
    }

    /** 玩家身上(饰品槽 / 背包 / 副手)是否带着卷轴。 */
    public static boolean carrying(Player player) {
        try {
            if (player == null) {
                return false;
            }
            Item item = scrollItem();
            if (item == null) {
                return false;
            }
            if (Superposition.hasCurio(player, item)) {
                return true;
            }
            for (ItemStack stack : player.getInventory().items) {
                if (isScroll(stack)) {
                    return true;
                }
            }
            return isScroll(player.getOffhandItem());
        }
        catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }
}
