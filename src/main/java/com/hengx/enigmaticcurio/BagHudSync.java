package com.hengx.enigmaticcurio;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.network.PacketDistributor;

/**
 * 把古旧书袋当前效果作为服务器到玩家自己的 S2C 快照发送。
 *
 * <p>书袋内容和魔法石英花属性都只在服务端可用。客户端只持有最近一份不可变快照；
 * 本类不扫描或修改物品栈、容器菜单或 Curios 槽。</p>
 *
 * <p>每 20 tick 重算一次并比较完整展示签名。登录、换维度和客户端请求会立即推送；
 * 另有 600 tick 心跳用于恢复丢失的更新包。</p>
 */
public final class BagHudSync {

    /** 每个玩家上一次成功发送的快照签名。 */
    private static final Map<UUID, String> LAST_SIGNATURE = new HashMap<>();

    /** 诊断节流:每人上一次打印的内容与时刻。 */
    private static final Map<UUID, Diag> LAST_DIAG = new HashMap<>();

    /** 客户端主动请求的节流:每人上一次处理请求的毫秒时刻(防刷包)。 */
    private static final Map<UUID, Long> LAST_REQUEST = new HashMap<>();

    /** 同一个客户端的请求最多 500 毫秒处理一次。 */
    private static final long REQUEST_THROTTLE_MILLIS = 500L;

    /** 服务端效果快照检查间隔(20 tick = 1 秒)。 */
    private static final int TICK_INTERVAL = 20;

    /** 每 600 tick(30 秒)发一次快照心跳。 */
    private static final int PACKET_HEARTBEAT_TICKS = 600;

    /** 诊断日志节流(毫秒)。 */
    private static final long DIAG_THROTTLE_MILLIS = 5000L;

    private BagHudSync() {
    }

    // ------------------------------------------------------------------ 事件

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        try {
            if (event.getServer() == null) {
                return;
            }
            int tick = event.getServer().getTickCount();
            if (tick % TICK_INTERVAL != 0) {
                return;
            }
            boolean heartbeat = tick % PACKET_HEARTBEAT_TICKS == 0;
            for (ServerPlayer player : event.getServer().getPlayerList().getPlayers()) {
                try {
                    tickUpdate(player, heartbeat, false, "周期");
                }
                catch (RuntimeException | LinkageError e) {
                    diagAlways(player, "异常:" + e);
                }
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // 快照失败绝不能影响游戏
        }
    }

    /** 登录时立即发一次;若 capability 尚未就绪,周期轮询会补发后续变化。 */
    @SubscribeEvent
    public static void onLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        try {
            if (event.getEntity() instanceof ServerPlayer player) {
                handleRequest(player, "登录");
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    /** 换维度后立即重新计算并向该玩家发送快照。 */
    @SubscribeEvent
    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        try {
            if (event.getEntity() instanceof ServerPlayer player) {
                handleRequest(player, "换维度");
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    /** 重生会产生新 ServerPlayer(同 UUID),清掉签名以确保下次快照发送。 */
    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        try {
            forget(event.getEntity() == null ? null : event.getEntity().getUUID());
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    /** 退出时清缓存,确保同一进程重登会收到快照。 */
    @SubscribeEvent
    public static void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        try {
            forget(event.getEntity() == null ? null : event.getEntity().getUUID());
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    // ------------------------------------------------------------------ 一次检查 / 一次请求

    /** 兼容旧调用:单个玩家的一次快照检查。 */
    public static boolean tickUpdate(ServerPlayer player) {
        return tickUpdate(player, false, false, "手动");
    }

    /**
     * 重算当前玩家快照;变化时发送,或由心跳强制发送。
     * @param heartbeat 即使内容没变也发送一次 S2C 快照
     * @param force 旧槽位强制重发标记;现在表示强制发送 S2C 快照
     * @param trigger 诊断日志里的触发原因
     * @return true 表示展示快照发生变化
     */
    public static boolean tickUpdate(ServerPlayer player, boolean heartbeat, boolean force, String trigger) {
        if (player == null) {
            return false;
        }
        List<BagHudEffects.Entry> entries = collect(player);
        String signature = BagHudEffects.signature(entries);
        String previous = LAST_SIGNATURE.get(player.getUUID());
        boolean changed = !signature.equals(previous);
        boolean packetSent = false;

        if (changed || heartbeat || force) {
            packetSent = sendPacket(player, entries);
            if (packetSent) {
                LAST_SIGNATURE.put(player.getUUID(), signature);
            }
        }
        if (changed || packetSent) {
            diag(player, trigger, entries, packetSent);
        }
        return changed;
    }

    /** 客户端主动请求时现算并立即发送一份;服务器只响应请求者。 */
    public static void handleRequest(ServerPlayer player) {
        handleRequest(player, "客户端请求");
    }

    public static void handleRequest(ServerPlayer player, String trigger) {
        try {
            if (player == null) {
                return;
            }
            if ("客户端请求".equals(trigger)) {
                long now = System.currentTimeMillis();
                Long last = LAST_REQUEST.get(player.getUUID());
                if (last != null && now - last < REQUEST_THROTTLE_MILLIS) {
                    return;
                }
                LAST_REQUEST.put(player.getUUID(), now);
            }
            List<BagHudEffects.Entry> entries = collect(player);
            String signature = BagHudEffects.signature(entries);
            boolean packetSent = sendPacket(player, entries);
            if (packetSent) {
                LAST_SIGNATURE.put(player.getUUID(), signature);
            }
            diag(player, trigger, entries, packetSent);
        }
        catch (RuntimeException | LinkageError e) {
            diagAlways(player, "请求处理异常:" + e);
        }
    }

    private static List<BagHudEffects.Entry> collect(ServerPlayer player) {
        return enabled() ? BagHudEffects.collect(player) : List.of();
    }

    public static void forget(UUID id) {
        if (id == null) {
            return;
        }
        LAST_SIGNATURE.remove(id);
        LAST_DIAG.remove(id);
        LAST_REQUEST.remove(id);
    }

    /** 清空签名缓存(自检/重登用)。 */
    public static void resetCache() {
        LAST_SIGNATURE.clear();
        LAST_DIAG.clear();
        LAST_REQUEST.clear();
    }

    private static boolean sendPacket(ServerPlayer player, List<BagHudEffects.Entry> entries) {
        try {
            if (player.connection == null) {
                return false;
            }
            CurioNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new CurioNetwork.BagEffectsPacket(BagHudEffects.toLines(entries)));
            return true;
        }
        catch (RuntimeException | LinkageError e) {
            diagAlways(player, "发快照失败:" + e);
            return false;
        }
    }

    // ------------------------------------------------------------------ 诊断

    private record Diag(long millis, String text) {
    }

    /** 一条诊断日志(5 秒节流,内容相同不重复刷)。 */
    private static void diag(ServerPlayer player, String trigger, List<BagHudEffects.Entry> entries,
        boolean packetSent) {
        try {
            BookBag.BagState state = BookBag.contents(player);
            StringBuilder sb = new StringBuilder();
            sb.append("触发=").append(trigger)
                .append(" 玩家=").append(player.getGameProfile().getName())
                .append(" capability=").append(state.describe())
                .append(" 条目=").append(entries.size())
                .append(" 发包=").append(packetSent ? "是" : "否")
                .append(" 签名=").append(Integer.toHexString(BagHudEffects.signature(entries).hashCode()));
            if (!entries.isEmpty()) {
                sb.append(" 内容=").append(BagHudEffects.toLines(entries));
            }
            emit(player, sb.toString());
        }
        catch (RuntimeException | LinkageError ignored) {
            // 诊断失败不影响游戏
        }
    }

    private static void diagAlways(ServerPlayer player, String text) {
        try {
            String name = player == null ? "?" : player.getGameProfile().getName();
            emit(player, "触发=异常 玩家=" + name + " " + text);
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    private static void emit(ServerPlayer player, String text) {
        long now = System.currentTimeMillis();
        UUID id = player == null ? null : player.getUUID();
        Diag last = id == null ? null : LAST_DIAG.get(id);
        if (last != null && text.equals(last.text()) && now - last.millis() < DIAG_THROTTLE_MILLIS) {
            return;
        }
        if (id != null) {
            LAST_DIAG.put(id, new Diag(now, text));
        }
        DebugLog.info("[书袋诊断] {}", text);
    }

    private static boolean enabled() {
        try {
            return CurioConfig.BAG_TOOLTIP_ENABLED.get();
        }
        catch (RuntimeException | LinkageError e) {
            return false;
        }
    }
}
