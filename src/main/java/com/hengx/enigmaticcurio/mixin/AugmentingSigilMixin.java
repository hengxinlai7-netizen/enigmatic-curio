package com.hengx.enigmaticcurio.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.hengx.enigmaticcurio.CurioConfig;
import com.hengx.enigmaticcurio.DebugLog;
import com.hengx.enigmaticcurio.PearlHandler;
import com.hengx.enigmaticcurio.PearlUtil;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 「附魔师的珍珠」→ 神化<b>强化台</b>不消耗强化符石。
 *
 * <h2>为什么需要它(根因)</h2>
 * <p>用户反馈的"强化台不消耗强化符石"是**另一张台子**:神化的
 * {@code dev.shadowsoffire.apotheosis.adventure.affix.augmenting.AugmentingMenu}
 * (强化 / 重掷,消耗 {@code sigils} —— 强化符石)。主模组当年就有一份 {@code AugmentingSigilMixin}
 * 覆盖它,而本模组最初只移植了重铸台那两份,所以强化台一直照扣符石。</p>
 *
 * <h2>做法</h2>
 * <p>点击期间把神化的最低数量检查视为已满足，并只跳过对强化符石槽的 {@code shrink}。
 * 不替换物品栈、不临时生成符石，所以空槽、少于费用、刚好够费用都能免费操作；其它物品与强化结果不变。</p>
 *
 * <p>目标方法名用 SRG {@code m_6366_}(= {@code clickMenuButton(Player,int)}),{@code javap} 已核对
 * Apotheosis 7.4.8;{@code remap = false} + {@code require = 0},神化换名时静默跳过。</p>
 *
 * <h2>诊断</h2>
 * <p>进方法、退还符石都打一条**不受 {@code debugLog} 门控**的日志(5 秒节流),
 * 下次看日志就能确认"到底进没进这个类"。</p>
 */
@Mixin(value = dev.shadowsoffire.apotheosis.adventure.affix.augmenting.AugmentingMenu.class, remap = false)
public abstract class AugmentingSigilMixin {

    /** 强化符石槽(神化自己的方法)。 */
    @Shadow(remap = false)
    public abstract ItemStack getSigils();

    @Unique
    private boolean enigmaticcurio$freeClick;

    @Unique
    private int enigmaticcurio$buttonId;

    @Inject(method = "m_6366_(Lnet/minecraft/world/entity/player/Player;I)Z",
        at = @At("HEAD"), remap = false, require = 0)
    private void enigmaticcurio$beforeClick(Player player, int buttonId, CallbackInfoReturnable<Boolean> cir) {
        try {
            this.enigmaticcurio$freeClick = false;
            this.enigmaticcurio$buttonId = buttonId;
            boolean free = freeFor(player);
            PearlHandler.warnThrottled("enter-augmenting",
                "[附魔珍珠-强化台] 进入 AugmentingMenu#clickMenuButton id={} 玩家={} 免符石={}",
                buttonId, player == null ? "null" : player.getName().getString(), free);
            this.enigmaticcurio$freeClick = free;
        }
        catch (RuntimeException | LinkageError e) {
            this.enigmaticcurio$freeClick = false;
            DebugLog.warn("[附魔珍珠-强化台] HEAD 注入异常({}),按原样扣符石", e.toString());
        }
    }

    @Redirect(method = "m_6366_(Lnet/minecraft/world/entity/player/Player;I)Z",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;m_41613_()I"),
        remap = false, require = 0)
    private int enigmaticcurio$ignoreSigilShortage(ItemStack stack) {
        try {
            if (this.enigmaticcurio$freeClick && stack == this.getSigils()) {
                int minimum = (this.enigmaticcurio$buttonId & 1) == 0 ? 2 : 1;
                return Math.max(stack.getCount(), minimum);
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // Fall back to the actual count and preserve Apotheosis' normal check.
        }
        return stack.getCount();
    }

    @Redirect(method = "m_6366_(Lnet/minecraft/world/entity/player/Player;I)Z",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;m_41774_(I)V"),
        remap = false, require = 0)
    private void enigmaticcurio$skipSigilShrink(ItemStack stack, int amount) {
        try {
            if (this.enigmaticcurio$freeClick && stack == this.getSigils()) {
                return;
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // Fall through to the vanilla consumption path.
        }
        stack.shrink(amount);
    }

    @Inject(method = "m_6366_(Lnet/minecraft/world/entity/player/Player;I)Z",
        at = @At("RETURN"), remap = false, require = 0)
    private void enigmaticcurio$afterClick(Player player, int buttonId, CallbackInfoReturnable<Boolean> cir) {
        boolean free = this.enigmaticcurio$freeClick;
        this.enigmaticcurio$freeClick = false;
        if (free && Boolean.TRUE.equals(cir.getReturnValue())) {
            PearlHandler.warnThrottled("augsigil",
                "[附魔珍珠-强化台] 操作成功，未消耗强化符石(珍珠在场)");
        }
    }

    /** 配置允许 且 玩家携带珍珠(主模组强化台用"携带即算"的口径)。 */
    private static boolean freeFor(Player player) {
        try {
            return CurioConfig.PEARL_FIX_REFORGE.get() && PearlUtil.wearing(player);
        }
        catch (RuntimeException | LinkageError e) {
            return false;
        }
    }
}
