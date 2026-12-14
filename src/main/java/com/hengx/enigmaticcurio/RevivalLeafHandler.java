package com.hengx.enigmaticcurio;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 复苏之叶的飞行开关。
 *
 * <p>扩展的 {@code RevivalLeaf#handleFlight} 在"附近有植物"时自己授予 {@code abilities.mayfly}
 * （字节码见 {@code RevivalLeafFlightMixin} 的类注释）。本类只负责:</p>
 * <ul>
 *   <li>读取 / 写入开关状态(存在物品 NBT {@value #NBT_KEY},<b>键不存在 = 开</b>);</li>
 *   <li>在 {@code handleFlight} 执行期间回答一个唯一的问题:
 *       <b>这一次调用要不要被开关压制?</b>(见 {@link #suppressed()});</li>
 *   <li>给 {@link ItemToggleHandler} 提供"这叠是不是复苏之叶 / 当前是否关闭"的判定。</li>
 * </ul>
 *
 * <h2>为什么改成"压制"而不是"事后撤销"</h2>
 * <p>旧实现是 {@code @Inject(RETURN)} 里把 {@code mayfly} 改回 {@code false}。那是<b>事后</b>撤销,
 * 区别不出来"这次 mayfly 是谁置 true 的":同一个 boolean 被所有来源共用(创造/旁观/龙首/其它飞行模组),
 * 只要别的模组在同一 tick 里也置 true(尤其它每 tick 都置),我们那一脚就会把它踩掉;再顺手写
 * {@code flying = false} / 调 {@code onUpdateAbilities()} 更是把玩家直接踢下飞行。</p>
 *
 * <p>开关关闭时让扩展按倒计时结束叶子飞行。字段写入由 {@code @Redirect} 接管：
 * 只回收本处理器记录的叶子授予；回收前保留创造/旁观模式及 AttributesLib 的创造飞行属性。
 * 其他模组若只改同一个 {@code mayfly} boolean，且在叶子授予后才赋予飞行，游戏没有通用 API 能区分来源，本处理器也无法可靠识别该授予。</p>
 *
 * <h2>触发方式:Ctrl + 左键(客户端识手势 → 网络包 → 服务端写 NBT)</h2>
 * <p>以前的「潜行 + 右键」已作废:潜行右键会被 <b>Curios 抢去佩戴饰品</b>,开关根本点不到。
 * 现在由客户端 {@code client.ToggleKeyHandler} 捕获 Ctrl+左键 并发
 * {@link CurioNetwork.SlotTogglePacket} / {@link CurioNetwork.HandTogglePacket},
 * 服务端校验后写 NBT 并同步回客户端。</p>
 *
 * <p>本类**不再监听任何事件**(切换逻辑统一在 {@link ItemToggleHandler}),所以 mod 构造里也不需要注册它。</p>
 */
public final class RevivalLeafHandler {

    public static final ResourceLocation LEAF_ID = new ResourceLocation("enigmaticaddons", "revival_leaf");
    public static final String NBT_KEY = "enigmaticcurio:flightDisabled";

    /**
     * "本次 {@code handleFlight} 调用是否被开关压制"。
     *
     * <p><b>为什么用 ThreadLocal:</b>{@code handleFlight(Player)} 由饰品的 curioTick 在服务端线程上调用,
     * 处理器(HEAD 注入 → 字段写入的 {@code @Redirect} → RETURN 注入)全部在<b>同一次、同一线程的方法调用栈</b>里,
     * 中间不会切线程、也不会递归调用自己,所以读到的必然是本次调用的玩家。</p>
     *
     * <p><b>不会串线的保证:</b></p>
     * <ul>
     *   <li>HEAD 每次调用都 {@code set}(覆盖上一次残留),RETURN 一定 {@code remove};</li>
     *   <li>{@link #suppressed()} 缺省 {@code false} = <b>放行 = 扩展原行为</b>(fail-open):
     *       万一 HEAD 注入因版本差异没应用上,行为完全退回扩展本身,不会误伤任何东西;</li>
     *   <li>顺序上 HEAD 一定先于同一次调用里的字段写入执行(Mixin 注入的是方法最开头)。</li>
     * </ul>
     */
    private static final ResourceLocation CREATIVE_FLIGHT_ID =
            new ResourceLocation("attributeslib", "creative_flight");

    private static final Map<Player, Boolean> LEAF_GRANTED =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<FlightCall> FLIGHT_CALL = new ThreadLocal<>();

    private static final class FlightCall {
        private final Player player;
        private final boolean suppressed;
        private boolean changedAbilities;
        private boolean revokingLeafGrant;

        private FlightCall(Player player, boolean suppressed) {
            this.player = player;
            this.suppressed = suppressed;
        }
    }

    private RevivalLeafHandler() {
    }

    public static boolean isLeaf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return id != null && LEAF_ID.equals(id);
    }

    /** 这一件术石的飞行是否已被玩家关掉(键不存在 = 开)。 */
    public static boolean isDisabled(ItemStack stack) {
        try {
            CompoundTag tag = stack.getTag();
            return tag != null && tag.getBoolean(NBT_KEY);
        }
        catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * 写入 / 清除"飞行已关闭"标记(清除时若 NBT 空了就一并清掉,不留空 CompoundTag)。
     * <p>只由服务端通过 {@link ItemToggleHandler} 调用。</p>
     */
    public static void setFlightDisabled(ItemStack stack, boolean disabled) {
        try {
            if (stack == null || stack.isEmpty()) {
                return;
            }
            if (disabled) {
                stack.getOrCreateTag().putBoolean(NBT_KEY, true);
                return;
            }
            CompoundTag tag = stack.getTag();
            if (tag == null) {
                return;
            }
            tag.remove(NBT_KEY);
            if (tag.isEmpty()) {
                stack.setTag(null);
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    /** 当前佩戴的复苏之叶是否关闭飞行；背包里的备用叶子不影响已佩戴叶子。 */
    public static boolean flightDisabled(Player player) {
        if (player == null) {
            return false;
        }
        try {
            Item leaf = Superposition.item(LEAF_ID.toString());
            if (leaf == null) {
                return false;
            }
            ItemStack worn = Superposition.getCurioStack(player, leaf);
            return !worn.isEmpty() && isDisabled(worn);
        }
        catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // 供 RevivalLeafFlightMixin 使用
    // ------------------------------------------------------------------

    public static void enterHandleFlight(Player player) {
        boolean disabled;
        try {
            disabled = player != null && flightDisabled(player);
        }
        catch (RuntimeException | LinkageError ignored) {
            disabled = false;
        }
        FLIGHT_CALL.set(new FlightCall(player, disabled));
    }

    public static void enterUnequipFlight(Player player) {
        FLIGHT_CALL.set(new FlightCall(player, false));
    }

    public static void exitHandleFlight(Player player, Integer timer) {
        try {
            if (player != null && (timer == null || timer <= 0)) {
                LEAF_GRANTED.remove(player);
            }
        }
        finally {
            FLIGHT_CALL.remove();
        }
    }

    public static void exitUnequipFlight(Player player) {
        try {
            if (player != null) {
                LEAF_GRANTED.remove(player);
            }
        }
        finally {
            FLIGHT_CALL.remove();
        }
    }

    public static boolean suppressed() {
        FlightCall call = FLIGHT_CALL.get();
        return call != null && call.suppressed;
    }

    /** Called only at RevivalLeaf's mayfly field writes. */
    public static boolean allowMayflyWrite(boolean value) {
        FlightCall call = FLIGHT_CALL.get();
        if (call == null) {
            return true;
        }
        if (value) {
            // The leaf only claims ownership when it changes mayfly from false to true.
            // If another source already granted the shared ability, leave that grant unowned.
            if (call.player != null && !call.player.getAbilities().mayfly) {
                LEAF_GRANTED.put(call.player, Boolean.TRUE);
                call.changedAbilities = true;
            }
            return true;
        }
        if (call.player == null) {
            return false;
        }
        if (hasCreativeFlight(call.player)) {
            LEAF_GRANTED.remove(call.player);
            return false;
        }
        if (LEAF_GRANTED.remove(call.player) == null) {
            return false;
        }
        call.revokingLeafGrant = true;
        call.changedAbilities = true;
        return true;
    }

    /** 复苏之叶 curioTick 的植物减速只在它自己的飞行开关开启时运行。 */
    public static boolean allowPlantFlightDrag(Player player) {
        try {
            return player == null || !flightDisabled(player);
        }
        catch (RuntimeException | LinkageError ignored) {
            return true;
        }
    }

    private static boolean hasCreativeFlight(Player player) {
        try {
            Attribute attribute = ForgeRegistries.ATTRIBUTES.getValue(CREATIVE_FLIGHT_ID);
            return player.isCreative() || player.isSpectator()
                    || (attribute != null && player.getAttributeValue(attribute) > 0.0D);
        }
        catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    public static boolean allowFlyingWrite(boolean value) {
        FlightCall call = FLIGHT_CALL.get();
        return call == null || value || call.revokingLeafGrant;
    }

    public static boolean allowAbilitySync() {
        FlightCall call = FLIGHT_CALL.get();
        return call == null || call.changedAbilities;
    }
}
