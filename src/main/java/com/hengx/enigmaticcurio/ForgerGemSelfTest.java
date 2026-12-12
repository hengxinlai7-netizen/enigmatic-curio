package com.hengx.enigmaticcurio;

import com.mojang.logging.LogUtils;
import net.minecraftforge.event.server.ServerStartedEvent;

/** 锻造者宝石上限自检:只在 -Denigmaticcurio.selftest=forgergem 时运行。 */
public final class ForgerGemSelfTest {

    private static final String TAG = "[ForgerGemSelfTest]";
    private static boolean allPass = true;

    private ForgerGemSelfTest() {
    }

    public static void register() {
        String mode = System.getProperty("enigmaticcurio.selftest", "");
        if (mode.contains("forgergem")) {
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(ForgerGemSelfTest.class);
            log(" 已注册(selftest=forgergem)");
        }
    }

    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        try {
            run();
        }
        catch (Throwable t) {
            log(" ABORTED " + t);
            allPass = false;
        }
        finally {
            log(" summary => " + (allPass ? "PASS" : "FAIL"));
            log(" ALL-RESULT " + (allPass ? "PASS" : "FAIL"));
            event.getServer().halt(false);
        }
    }

    private static void run() {
        pass("F1", "取环境上限 3/5 -> 5", ForgerGemMax.choose(3, 5, true) == 5);
        pass("F2", "只取原版 3/5 -> 3", ForgerGemMax.choose(3, 5, false) == 3);
        pass("F3", "神化不可用 3/-1 -> 3", ForgerGemMax.choose(3, -1, true) == 3);
        pass("F4", "神化更低 5/3 -> 5", ForgerGemMax.choose(5, 3, true) == 5);
        pass("F5", "非法原版值兜底 0/5 -> 5", ForgerGemMax.choose(0, 5, true) == 5);
        pass("F6", "配置默认取环境上限", CurioConfig.FORGER_GEM_CREATIVE_MAX.get());
        pass("F7", "handler 已接入 ForgerGemMax", wired());
    }

    private static boolean wired() {
        try (var in = ForgerGemSelfTest.class.getResourceAsStream(
                "/com/hengx/enigmaticcurio/ForgerGemAnvilHandler.class")) {
            if (in == null) {
                return false;
            }
            String text = new String(in.readAllBytes(),
                    java.nio.charset.StandardCharsets.ISO_8859_1);
            return text.contains("ForgerGemMax");
        }
        catch (Throwable t) {
            return false;
        }
    }

    private static void pass(String name, String detail, boolean ok) {
        if (!ok) {
            allPass = false;
        }
        log(" " + name + " " + detail + (ok ? "  [PASS]" : "  [FAIL]"));
        log(" " + name + "-RESULT " + (ok ? "PASS" : "FAIL"));
    }

    private static void log(String message) {
        LogUtils.getLogger().info(TAG + message);
    }
}
