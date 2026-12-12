package com.hengx.enigmaticcurio;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;

/** Independent bloodbath settings, config/enigmaticcurio-bloodbath.toml. */
public final class BloodbathConfig {
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.ConfigValue<String> MODE;
    public static final ForgeConfigSpec.DoubleValue FIXED_VALUE;
    public static final ForgeConfigSpec.DoubleValue PERCENT;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.push("health");
        MODE = b.comment("压血模式: fixed = 固定生命值; percent = 当前最大生命值的百分比。默认 fixed。")
                .define("mode", "fixed", o -> o instanceof String s
                        && ("fixed".equalsIgnoreCase(s) || "percent".equalsIgnoreCase(s)));
        FIXED_VALUE = b.comment("固定模式的生命值。1 点 = 半颗心。默认 1。实际不会超过最大生命。")
                .defineInRange("fixedValue", 1.0D, 0.5D, (double) Float.MAX_VALUE);
        PERCENT = b.comment("百分比模式的百分数。10 表示最大生命值的 10%。默认 10。",
                        "计算结果最低 0.5 点，最高为当前最大生命值。压血后受伤仍消耗假血条，治疗不能补回。")
                .defineInRange("percent", 10.0D, 0.001D, 100.0D);
        b.pop();
        SPEC = b.build();
    }

    private BloodbathConfig() {}

    public static void register() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, SPEC, "enigmaticcurio-bloodbath.toml");
    }

    public static boolean percentage() {
        return "percent".equalsIgnoreCase(MODE.get());
    }

    public static String description() {
        if (percentage()) {
            return String.format(java.util.Locale.ROOT, "%.3g%% 最大生命值", PERCENT.get());
        }
        double fixed = FIXED_VALUE.get();
        if (Math.abs(fixed - 1.0D) < 1.0E-9D
                && Math.abs(CurioConfig.BLOODBATH_LOCK_VALUE.get() - 1.0D) > 1.0E-9D) {
            fixed = CurioConfig.BLOODBATH_LOCK_VALUE.get();
        }
        return String.format(java.util.Locale.ROOT, "%.3g", fixed);
    }

    public static float limit(float maxHealth) {
        boolean percent = percentage();
        double amount = percent ? PERCENT.get() : FIXED_VALUE.get();
        // Existing installs may still have customized the original bloodbathLockValue key.
        if (!percent && Math.abs(amount - 1.0D) < 1.0E-9D
                && Math.abs(CurioConfig.BLOODBATH_LOCK_VALUE.get() - 1.0D) > 1.0E-9D) {
            amount = CurioConfig.BLOODBATH_LOCK_VALUE.get();
        }
        return calculate(maxHealth, percent, amount);
    }

    /** Pure calculation shared by real entry points and regression tests. */
    public static float calculate(float maxHealth, boolean percentage, double amount) {
        float max = Float.isFinite(maxHealth) && maxHealth > 0.0F ? maxHealth : 20.0F;
        double safe = Double.isFinite(amount) && amount > 0 ? amount : (percentage ? 10.0 : 1.0);
        double wanted = percentage ? (double) max * Math.min(100.0, safe) / 100.0 : safe;
        return (float) Math.min(max, Math.max(Math.min(0.5D, max), wanted));
    }
}
