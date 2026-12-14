package com.hengx.enigmaticcurio;

import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;

/** 磁吸戒指 / 超级磁吸戒指:从配置读取吸取范围(纯反射,不改神秘遗物代码)。 */
public final class MagnetRangeHandler {

    public static final int TARGET_RANGE = 36;
    private static final int MIN_MAX = 64;

    private static final String[] CLASSES = {
        "com.aizistral.enigmaticlegacy.items.MagnetRing",
        "com.aizistral.enigmaticlegacy.items.SuperMagnetRing"
    };

    private MagnetRangeHandler() {
    }

    @SubscribeEvent
    public static void onCommonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(MagnetRangeHandler::apply);
    }

    @SubscribeEvent
    public static void onServerAboutToStart(ServerAboutToStartEvent event) {
        apply();
    }

    @SubscribeEvent
    public static void onConfigReloading(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == CurioConfig.SPEC) {
            apply();
        }
    }

    public static void apply() {
        int targetRange;
        try {
            targetRange = CurioConfig.MAGNET_RANGE.get();
        }
        catch (RuntimeException | LinkageError e) {
            targetRange = TARGET_RANGE;
        }
        for (String name : CLASSES) {
            try {
                Class<?> type = Class.forName(name, false, MagnetRangeHandler.class.getClassLoader());
                Object param = type.getField("range").get(null);
                if (param == null) {
                    continue;
                }
                int oldMax = (int) param.getClass().getMethod("getMaxValue").invoke(param);
                if (oldMax > 0 && oldMax < targetRange) {
                    param.getClass().getMethod("setMaxValue", int.class).invoke(param, MIN_MAX);
                }
                int before = (int) param.getClass().getMethod("getValue").invoke(param);
                param.getClass().getMethod("setValue", int.class).invoke(param, targetRange);
                EnigmaticCurio.LOGGER.info("[磁吸] {} 吸取范围 {} -> {}", shortName(name), before, targetRange);
            }
            catch (ClassNotFoundException ignored) {
                // 没装神秘遗物
            }
            catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                EnigmaticCurio.LOGGER.warn("[磁吸] 修改 {} 失败: {}", shortName(name), e.toString());
            }
        }
    }

    private static String shortName(String n) {
        int i = n.lastIndexOf('.');
        return i < 0 ? n : n.substring(i + 1);
    }
}