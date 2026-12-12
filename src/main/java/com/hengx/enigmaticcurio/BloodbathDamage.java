package com.hengx.enigmaticcurio;

/**
 * 「血战沙场之证」假血条的**伤害分配算术**。
 *
 * <p>Pure helpers for validating damage values and fake-health thresholds. Production damage handling runs
 * at {@code LivingDamageEvent}, after vanilla armor, enchantment protection and absorption have produced
 * the final damage amount.</p>
 */
public final class BloodbathDamage {

    /** 一次伤害在「金心(absorption)→ 假血条」之间的分配结果。 */
    public static final class Split {

        /** 被金心吃掉的伤害(要从 absorption 里减掉)。 */
        public final float absorbed;

        /** 穿透金心、需要从假血条里扣的伤害。 */
        public final float overflow;

        Split(float absorbed, float overflow) {
            this.absorbed = absorbed;
            this.overflow = overflow;
        }

        @Override
        public String toString() {
            return "Split{absorbed=" + this.absorbed + ", overflow=" + this.overflow + '}';
        }
    }

    private BloodbathDamage() {
    }

    /**
     * 把一次伤害拆成"金心吃掉的部分"和"要记到假血条上的部分"。
     *
     * <p>非法输入(非正数 / NaN / 无穷)一律当成"没有伤害":{@code absorbed = 0},
     * {@code overflow = 0},调用方不要做任何扣减,交给原版。</p>
     */
    public static Split split(float absorption, float amount) {
        if (!(amount > 0.0F) || !Float.isFinite(amount)) {
            return new Split(0.0F, 0.0F);
        }
        float absorbable = Float.isFinite(absorption) ? Math.max(0.0F, absorption) : 0.0F;
        float absorbed = Math.min(absorbable, amount);
        return new Split(absorbed, amount - absorbed);
    }

    /** 假血条扣掉 {@code overflow} 之后会不会死(假血 ≤ 0 才真死)。 */
    public static boolean isFatal(float fakeHealth, float overflow) {
        return fakeHealth - overflow <= 0.0F;
    }

    /** 扣完之后的假血条(夹在 0 以上,NBT 里绝不写负数)。 */
    public static float after(float fakeHealth, float overflow) {
        return Math.max(0.0F, fakeHealth - overflow);
    }
}
