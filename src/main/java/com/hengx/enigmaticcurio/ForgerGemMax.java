package com.hengx.enigmaticcurio;

/** 锻造者宝石的升级上限选择(纯逻辑,便于自检)。 */
public final class ForgerGemMax {

    private ForgerGemMax() {
    }

    /**
     * @param vanilla 原版 Enchantment#getMaxLevel()
     * @param apoth   神化 EnchHooks#getMaxLevel()(不可用时为 -1)
     * @param useEnv  true = 取环境实际上限(铁砧/创造栏/ JEI 显示的那个值)
     */
    public static int choose(int vanilla, int apoth, boolean useEnv) {
        int base = Math.max(1, vanilla);
        if (!useEnv || apoth <= 0) {
            return base;
        }
        return Math.max(base, apoth);
    }
}
