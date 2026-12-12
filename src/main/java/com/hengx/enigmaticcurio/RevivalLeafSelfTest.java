package com.hengx.enigmaticcurio;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;

/** Opt-in server integration test: -Denigmaticcurio.selftest=leafflight. */
@Mod.EventBusSubscriber(modid = EnigmaticCurio.MODID)
public final class RevivalLeafSelfTest {
    private static int passed;

    @SubscribeEvent
    public static void run(ServerStartedEvent event) {
        if (!"leafflight".equals(System.getProperty("enigmaticcurio.selftest"))) return;
        try {
            CountingPlayer player = new CountingPlayer(event);
            Item leaf = ForgeRegistries.ITEMS.getValue(RevivalLeafHandler.LEAF_ID);
            check("leaf registered", leaf != null);
            ItemStack stack = new ItemStack(leaf);
            var inventory = CuriosApi.getCuriosInventory(player).orElseThrow(IllegalStateException::new);
            var slots = inventory.getCurios().values().stream()
                    .map(handler -> handler.getStacks()).filter(handler -> handler.getSlots() > 0)
                    .findFirst().orElseThrow(IllegalStateException::new);
            slots.setStackInSlot(0, stack);
            check("worn leaf lookup", Superposition.getCurioStack(player, leaf) == stack);
            player.setPos(0.5D, 100.0D, 0.5D);
            BlockPos plant = new BlockPos(1, 100, 0);
            var previous = player.level().getBlockState(plant);
            player.level().setBlock(plant, Blocks.OAK_LEAVES.defaultBlockState(), 3);
            Method tick = leaf.getClass().getDeclaredMethod("handleFlight", Player.class);
            tick.setAccessible(true);
            Method curioTick = leaf.getClass().getMethod("curioTick", SlotContext.class, ItemStack.class);
            Method unequip = leaf.getClass().getMethod("onUnequip", SlotContext.class,
                    ItemStack.class, ItemStack.class);
            @SuppressWarnings("unchecked")
            Map<Player, Integer> timers = (Map<Player, Integer>) leaf.getClass().getField("flyMap").get(leaf);
            timers.put(player, 0);
            try {
                // Real transformed handleFlight, including the plant check and all redirects.
                tick.invoke(leaf, player);
                check("leaf grants flight near plants", player.getAbilities().mayfly);
                player.getAbilities().flying = true;
                RevivalLeafHandler.setFlightDisabled(stack, true);
                int before = player.syncs;
                for (int i = 0; i < 5; i++) tick.invoke(leaf, player);
                check("leaf-only disable revokes permission and flying",
                        !player.getAbilities().mayfly && !player.getAbilities().flying);
                check("leaf-only revoke synchronizes once", player.syncs == before + 1);
                check("disabled leaf cannot grant again", timers.get(player) == 0);
                tick.invoke(leaf, player);
                check("disabled leaf remains grounded", !player.getAbilities().mayfly);

                MobEffect flying = ForgeRegistries.MOB_EFFECTS.getValue(
                        new ResourceLocation("attributeslib", "flying"));
                check("AttributesLib flying effect registered", flying != null);
                RevivalLeafHandler.setFlightDisabled(stack, false);
                tick.invoke(leaf, player); // leaf owns the original grant, then charm adds its effect
                check("leaf re-enabled grants again", player.getAbilities().mayfly);
                var attribute = ForgeRegistries.ATTRIBUTES.getValue(
                        new ResourceLocation("attributeslib", "creative_flight"));
                check("creative flight attribute registered", attribute != null);
                var attributeInstance = player.getAttribute(attribute);
                check("player has creative flight attribute", attributeInstance != null);
                double originalAttribute = attributeInstance.getBaseValue();
                attributeInstance.setBaseValue(1.0D); // Same active value applied by FlyingEffect.
                check("creative flight attribute active", player.getAttributeValue(attribute) > 0);
                player.getAbilities().flying = true;
                var slotContext = new SlotContext("curio", player, 0, false, true);
                RevivalLeafHandler.setFlightDisabled(stack, true);
                player.setDeltaMovement(new Vec3(0.0D, 0.2D, 0.0D));
                curioTick.invoke(leaf, slotContext, stack);
                check("disabled leaf does not drag external flight downward",
                        Math.abs(player.getDeltaMovement().y - 0.2D) < 1.0E-9D);
                RevivalLeafHandler.setFlightDisabled(stack, false);
                player.setDeltaMovement(new Vec3(0.0D, 0.2D, 0.0D));
                curioTick.invoke(leaf, slotContext, stack);
                check("enabled leaf keeps its plant flight drag",
                        Math.abs(player.getDeltaMovement().y - 0.188D) < 1.0E-6D);
                RevivalLeafHandler.setFlightDisabled(stack, true);
                player.getAbilities().flying = true;
                player.setDeltaMovement(new Vec3(0.0D, 0.2D, 0.0D));
                before = player.syncs;
                for (int i = 0; i < 5; i++) tick.invoke(leaf, player);
                check("leaf disable preserves charm permission and ongoing flight",
                        player.getAbilities().mayfly && player.getAbilities().flying);
                check("preserving charm sends no leaf ability packet", player.syncs == before);
                check("leaf timer drains while charm active", timers.get(player) == 0);
                unequip.invoke(leaf, new SlotContext("curio", player, 0, false, true), ItemStack.EMPTY, stack);
                check("unequip after disable preserves charm flight",
                        player.getAbilities().mayfly && player.getAbilities().flying);

                // Also exercise direct unequip while the leaf still owns a live grant.
                attributeInstance.setBaseValue(originalAttribute);
                player.getAbilities().mayfly = false;
                player.getAbilities().flying = false;
                RevivalLeafHandler.setFlightDisabled(stack, false);
                tick.invoke(leaf, player);
                attributeInstance.setBaseValue(1.0D);
                player.getAbilities().flying = true;
                before = player.syncs;
                unequip.invoke(leaf, new SlotContext("curio", player, 0, false, true), ItemStack.EMPTY, stack);
                check("direct unequip preserves later charm source",
                        player.getAbilities().mayfly && player.getAbilities().flying && player.syncs == before);
                attributeInstance.setBaseValue(originalAttribute);
                player.getAbilities().mayfly = false;
                RevivalLeafHandler.setFlightDisabled(stack, false);
                tick.invoke(leaf, player);
                player.getAbilities().flying = true;
                unequip.invoke(leaf, new SlotContext("curio", player, 0, false, true), ItemStack.EMPTY, stack);
                check("leaf-only unequip still revokes both flags",
                        !player.getAbilities().mayfly && !player.getAbilities().flying);
            } finally {
                timers.remove(player);
                player.level().setBlock(plant, previous, 3);
                slots.setStackInSlot(0, ItemStack.EMPTY);
            }
            LogUtils.getLogger().info("[RevivalLeafSelfTest] ALL-RESULT PASS checks={}", passed);
        } catch (Throwable error) {
            LogUtils.getLogger().error("[RevivalLeafSelfTest] ALL-RESULT FAIL", error);
        } finally {
            event.getServer().halt(false);
        }
    }

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
        passed++;
        LogUtils.getLogger().info("[RevivalLeafSelfTest] PASS {}", name);
    }

    // No live client connection: count the real mixin's ability-sync calls instead.
    private static final class CountingPlayer extends ServerPlayer {
        private int syncs;
        private CountingPlayer(ServerStartedEvent event) {
            super(event.getServer(), event.getServer().overworld(),
                    new GameProfile(UUID.randomUUID(), "leaf_flight_test"));
        }
        @Override public void onUpdateAbilities() { syncs++; }
    }
}
