package com.hengx.enigmaticcurio;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * 神秘遗物饰品增强 —— 只做「对现有饰品的修改」,不新增任何物品。
 *
 * <h2>四个「开关」统一用 Ctrl + 左键</h2>
 * 复苏之叶飞行 / 万钧之护雷击 / 血战沙场之证锁血 / 书籍锁定,全部走同一条链路:
 * 客户端 {@code client.ToggleKeyHandler} 识别 Ctrl+左键 → {@link CurioNetwork} 发包 →
 * 服务端 {@link ItemToggleHandler} 校验并写物品 NBT → 同步回客户端。
 * <p><b>旧的「潜行 + 右键」已全部作废</b>:那个手势会被 Curios 抢去佩戴饰品,开关点不到。</p>
 *
 * <ul>
 *   <li>磁吸戒指 / 超级磁吸戒指:吸取范围改为 36 格;</li>
 *   <li>复苏之叶:Ctrl+左键 开关它自己授予的创造飞行(不影响其它来源的飞行);</li>
 *   <li>血战沙场之证:自带锁定 1 血,Ctrl+左键 切换;</li>
 *   <li>书籍:Ctrl+左键 锁定,锁定后右键不再打开;</li>
 *   <li>冒险者之证 / 绝望者证章:可正常挖掘方块;手持冒险者之证死亡转化为绝望者证章;</li>
 *   <li>失落引擎:拦截闪电惩罚(必死 + 摧毁护甲/饰品);</li>
 *   <li>锻造者的宝石:铁砧上两本同级同附魔书直接升满级;</li>
 *   <li>无知诅咒卷轴:单次获得的经验加上限,防溢出;</li>
 *   <li>无止暴食之证:饱食度锁 0、饱和度锁 1;</li>
 *   <li>末影之戒 / 末影箱:容量扩到 54 格(9x6);</li>
 *   <li>救赎之戒:不破损、隐藏背叛条、可与七咒之戒同戴(mixin);</li>
 *   <li>七咒之戒:古旧书袋收齐三书时修正第四重咒(mixin);</li>
 *   <li>万钧之护卷轴:雷击可开关(Ctrl+左键)、加成改为「全伤害」乘法(与地狱刃片同口径);</li>
 *   <li><b>1.1.9</b>:万钧之护的雷击开关现在同时拦「累积电荷」和「真正落雷」两段
 *       (以前只拦累积,残留在目标身上的电荷照样会劈下来 —— 即"关了雷击还能打出来");</li>
 *   <li>附魔师的珍珠:兼容神化附魔台;重铸台(神化 / 远古)与强化台不消耗材料与符石(mixin)。</li>
 * </ul>
 */
@Mod(EnigmaticCurio.MODID)
public class EnigmaticCurio {

    public static final String MODID = "enigmaticcurio";
    public static final Logger LOGGER = LogUtils.getLogger();

    public EnigmaticCurio() {
        // 正式版: 本模组日志全关(log4j 层 OFF)
        try {
            org.apache.logging.log4j.core.LoggerContext quietCtx =
                    (org.apache.logging.log4j.core.LoggerContext) org.apache.logging.log4j.LogManager.getContext(false);
            // 日志级别: -Dhengx.loglevel=OFF|FATAL|ERROR|WARN|INFO|DEBUG (默认 FATAL)

            quietCtx.getConfiguration().getLoggerConfig("enigmaticcurio").setLevel(

                    org.apache.logging.log4j.Level.toLevel(System.getProperty("hengx.loglevel", "FATAL"),

                            org.apache.logging.log4j.Level.FATAL));
            quietCtx.updateLoggers();
        }
        catch (Throwable ignored) {
        }

        CurioConfig.register();
        BloodbathConfig.register();
        // 客户端 Ctrl+左键 → 服务端写 NBT 的唯一通道(必须在双端都注册)
        CurioNetwork.register();
        MinecraftForge.EVENT_BUS.register(MagnetRangeHandler.class);
        MinecraftForge.EVENT_BUS.register(GluttonyCharmHandler.class);
        MinecraftForge.EVENT_BUS.register(EngineGuardHandler.class);
        MinecraftForge.EVENT_BUS.register(BookLockHandler.class);
        MinecraftForge.EVENT_BUS.register(AdventureCharmHandler.class);
        MinecraftForge.EVENT_BUS.register(BerserkCharmHandler.class);
        MinecraftForge.EVENT_BUS.register(XpScrollCapHandler.class);
        MinecraftForge.EVENT_BUS.register(BagHudSync.class);
        MinecraftForge.EVENT_BUS.register(ForgerGemAnvilHandler.class);
        MinecraftForge.EVENT_BUS.register(ItemTooltips.class);
        // 万钧之护:全伤害加成(LivingHurtEvent,口径与扩展地狱刃片一致)
        MinecraftForge.EVENT_BUS.register(ScrollDamageHandler.class);
        // 万钧之护:雷击开关的兜底闸(不依赖 mixin 注入点是否还在,见 ScrollLightningGuard)
        MinecraftForge.EVENT_BUS.register(ScrollLightningGuard.class);
        FMLJavaModLoadingContext.get().getModEventBus().addListener(MagnetRangeHandler::onCommonSetup);
        FMLJavaModLoadingContext.get().getModEventBus().addListener(MagnetRangeHandler::onConfigReloading);
        // 万钧之护:雷击开关自检(只在 -Denigmaticcurio.selftest=lightning 时注册,正式游戏里不参与)
        LightningSelfTest.register();
        // 书袋效果:服务端反射/枚举/排序自检(只在 -Denigmaticcurio.selftest=bag 时注册,正式游戏里不参与)
        BagSelfTest.register();
        // 扩展惩罚态抑制:纯判定 + 反射冒烟自检(只在 -Denigmaticcurio.selftest=addonpunished 时注册)
        AddonPunishedSelfTest.register();
        ForgerGemSelfTest.register();
        BloodbathSelfTest.register();
        // 万钧之护:配置当前值(加载 / 热重载各打一条,受 debugLog 门控)
        FMLJavaModLoadingContext.get().getModEventBus().addListener(ConfigLogHandler::onLoading);
        FMLJavaModLoadingContext.get().getModEventBus().addListener(ConfigLogHandler::onReloading);
        // 万钧之护:启动自检扩展的两个注入目标还在不在(改名/改版会直接进日志)
        FMLJavaModLoadingContext.get().getModEventBus().addListener((FMLCommonSetupEvent event) -> ScrollHandler.probeAddonTargets());
        // 珍珠:启动时用反射核对一次注入目标是否存在(不受 debugLog 门控,缺失/改名会直接进日志)
        FMLJavaModLoadingContext.get().getModEventBus().addListener(PearlHandler::probeTargets);
        MagnetRangeHandler.apply();
    }
}
