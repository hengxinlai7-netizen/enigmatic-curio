package com.hengx.enigmaticcurio;

import java.util.List;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;

/** 客户端保存的玩家专属书袋效果 S2C 快照缓存。 */
public final class BagHudClient {

    /** {@code null} 表示尚未收到快照;空列表表示服务器确认当前没有可显示效果。 */
    private static volatile List<BagHudEffects.Entry> cache;

    /** 最近一次收到快照的时刻(毫秒),诊断用。 */
    private static volatile long lastAcceptMillis;

    /** 最后一次请求快照的时刻(毫秒),用于客户端请求节流。 */
    private static long lastRequestMillis;

    /** 客户端第一次发现尚无快照的时刻。 */
    private static long noDataSinceMillis;

    /** 诊断日志节流。 */
    private static long lastNoteMillis;
    private static String lastNote = "";

    private BagHudClient() {
    }

    /** 收到服务端推来的玩家专属快照。 */
    public static void accept(List<BagHudEffects.Entry> entries) {
        cache = List.copyOf(entries);
        lastAcceptMillis = System.currentTimeMillis();
        noDataSinceMillis = 0L;
    }

    /** 最近一次收到的服务端快照;{@code null} = 从未收到。 */
    public static List<BagHudEffects.Entry> cache() {
        return cache;
    }

    /** 退出服务器 / 换端时清空缓存,避免把上个服务器的数据带到下一个。 */
    public static void reset() {
        cache = null;
        lastAcceptMillis = 0L;
        noDataSinceMillis = 0L;
        lastRequestMillis = 0L;
        lastNoteMillis = 0L;
        lastNote = "";
    }

    /** 没有快照时主动请求一次;服务端还会周期推送变化与心跳快照。 */
    public static void requestIfStale() {
        try {
            long now = System.currentTimeMillis();
            if (noDataSinceMillis == 0L) {
                noDataSinceMillis = now;
            }
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            if (now - lastRequestMillis < REQUEST_INTERVAL_MILLIS) {
                return;
            }
            lastRequestMillis = now;
            CurioNetwork.CHANNEL.sendToServer(new CurioNetwork.BagRequestPacket());
        }
        catch (RuntimeException | LinkageError ignored) {
            // 请求失败不影响渲染
        }
    }

    /** 超过宽限期仍未收到任何快照。 */
    public static boolean serverProvidedNothing() {
        try {
            long since = noDataSinceMillis;
            return cache == null && since != 0L
                && System.currentTimeMillis() - since >= NO_DATA_GRACE_MILLIS;
        }
        catch (RuntimeException ignored) {
            return false;
        }
    }

    /** 客户端 tooltip 数据来源诊断(5 秒节流)。 */
    public static void noteTooltip(String source, int count) {
        try {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            long now = System.currentTimeMillis();
            String text = source + "/" + count;
            if (text.equals(lastNote) && now - lastNoteMillis < 5000L) {
                return;
            }
            lastNote = text;
            lastNoteMillis = now;
            DebugLog.info("[书袋诊断] 客户端 tooltip 快照来源={} 条目数={} 最近接收={}",
                source, count, lastAcceptMillis == 0L ? "无" : lastAcceptMillis);
        }
        catch (RuntimeException | LinkageError ignored) {
            // 忽略
        }
    }

    /** 宽限:一次 20 tick 轮询再留一点余量。 */
    private static final long NO_DATA_GRACE_MILLIS = 1000L;

    /** 主动请求快照的节流间隔。 */
    private static final long REQUEST_INTERVAL_MILLIS = 1000L;
}
