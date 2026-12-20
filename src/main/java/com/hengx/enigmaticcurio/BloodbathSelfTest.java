package com.hengx.enigmaticcurio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.mojang.authlib.GameProfile;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingHealEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.fml.ModList;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.type.capability.ICuriosItemHandler;
import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;
import top.theillusivec4.curios.api.type.inventory.IDynamicStackHandler;

/**
 * Run with -Denigmaticcurio.selftest=bloodbath on a dedicated server.
 * Uses a real ServerPlayer and Forge-attached Curios capability, with no fake
 * provider or network connection. Verifies the "heal suppression only" behavior:
 * healing is blocked (LivingHealEvent / setHealth / SynchedEntityData / tick clamp)
 * while downward writes, damage events, absorption and inactive states are untouched.
 */
public final class BloodbathSelfTest {
    private static final String TAG = "[BloodbathSelfTest]";
    private static final String CEILING = "enigmaticcurio:BloodbathHealCeiling";
    private static final List<String> FAILED = new ArrayList<>();
    private static boolean registered, savedConfig, oldEnabled;
    private static MinecraftServer server;
    private static ServerPlayer player;
    private static IDynamicStackHandler slot;
    private static ItemStack charm;
    private static EntityDataAccessor<Float> healthKey;
    private static int passes;

    private BloodbathSelfTest() {}

    public static void register() {
        if (registered || !"bloodbath".equals(System.getProperty("enigmaticcurio.selftest", ""))) return;
        registered = true;
        MinecraftForge.EVENT_BUS.addListener(BloodbathSelfTest::onServerStarted);
        log("REGISTERED mode=bloodbath real-ServerPlayer Curios event-bus health-writes");
    }

    private static void onServerStarted(ServerStartedEvent event) {
        server = event.getServer();
        try {
            require("DEPENDENCY_CURIOS", ModList.get().isLoaded("curios"));
            require("DEPENDENCY_ENIGMATIC_LEGACY", ModList.get().isLoaded("enigmaticlegacy"));
            oldEnabled = CurioConfig.BLOODBATH_ENABLED.get();
            savedConfig = true;
            CurioConfig.BLOODBATH_ENABLED.set(true);
            ServerLevel level = server.overworld();
            require("OVERWORLD_AVAILABLE", level != null);
            player = new ServerPlayer(server, level,
                    new GameProfile(UUID.randomUUID(), "bloodbath_selftest"));
            require("REAL_SERVER_PLAYER", player.getClass() == ServerPlayer.class);
            require("MAX_HEALTH_ATTRIBUTE", player.getAttribute(Attributes.MAX_HEALTH) != null);
            healthKey = BloodbathHealthKey.enigmaticcurio$healthAccessor();
            require("HEALTH_ACCESSOR_APPLIED", healthKey != null);
            attachAndEquip();
            checkHealingAndWrites();
            checkAbsorptionAndDamage();
            checkAnchor();
            checkInactiveStates();
            checkRespawnAndMigration();
            finish();
        } catch (Throwable error) {
            abort("START", error);
        }
    }

    private static void attachAndEquip() {
        ICuriosItemHandler inventory = CuriosApi.getCuriosInventory(player).orElse(null);
        require("CURIO_CAPABILITY_ATTACHED", inventory != null);
        Item item = BerserkCharmHandler.charmItem();
        require("BERSERK_CHARM_REGISTERED", item != null);
        charm = new ItemStack(item);
        require("CHARM_ITEM_CAPABILITY", CuriosApi.getCurio(charm).isPresent());
        var validSlots = CuriosApi.getItemStackSlots(charm, player);
        String slotId = null;
        for (Map.Entry<String, ICurioStacksHandler> entry : inventory.getCurios().entrySet()) {
            IDynamicStackHandler candidate = entry.getValue().getStacks();
            if (candidate.getSlots() > 0 && validSlots.containsKey(entry.getKey())) {
                slot = candidate;
                slotId = entry.getKey();
                break;
            }
        }
        require("REAL_COMPATIBLE_CURIO_SLOT", slot != null);
        slot.setStackInSlot(0, charm);
        require("CURIO_INVENTORY_FINDS_CHARM", inventory.findFirstCurio(item).isPresent());
        require("LEGACY_FINDS_CURIO_STACK", Superposition.getCurioStack(player, item) == charm);
        require("EQUIPPED_LOCK_ACTIVE", BerserkCharmHandler.lockActive(player));
        require("ANTI_HEAL_ACTIVE", BerserkCharmHandler.isAntiHealActive(player));
        log("EQUIPPED slot=" + slotId + " index=0 via-real-Curios-inventory");
    }

    private static void checkHealingAndWrites() {
        player.setHealth(8);                       // downward write: must be allowed
        near("DAMAGE_DOWNWARD_SET_HEALTH", player.getHealth(), 8);
        tick();                                    // anchor initialises to 8
        near("ANCHOR_AFTER_DOWNWARD_HEALTH", ceiling(), 8);
        check("SHOULD_BLOCK_HEAL_UP", BerserkCharmHandler.shouldBlockHealing(player, 9));
        check("ALLOW_SET_HEALTH_EQUAL", !BerserkCharmHandler.shouldBlockHealing(player, 8));

        LivingHealEvent event = new LivingHealEvent(player, 5);
        MinecraftForge.EVENT_BUS.post(event);
        check("HEAL_EVENT_CANCELED", event.isCanceled());
        near("HEAL_EVENT_ZERO_AMOUNT", event.getAmount(), 0);
        player.heal(3);
        near("REAL_HEAL_BLOCKED", player.getHealth(), 8);

        player.setHealth(12);
        near("SET_HEALTH_HIGH_BLOCKED", player.getHealth(), 8);
        player.getEntityData().set(healthKey, 12.0F);
        near("DATA_SET_HIGH_BLOCKED", player.getHealth(), 8);
        player.getEntityData().set(healthKey, 12.0F, false);
        near("DATA_FORCE_FALSE_HIGH_BLOCKED", player.getHealth(), 8);
        player.getEntityData().set(healthKey, 12.0F, true);
        near("DATA_FORCE_TRUE_HIGH_BLOCKED", player.getHealth(), 8);
        check("DATA_REMAINS_AT_HEALTH", Math.abs(player.getEntityData().get(healthKey) - 8.0F) < 1.0E-4F);

        player.getEntityData().set(healthKey, 4.0F, true);
        near("DATA_SET_LOW_ALLOWED", player.getHealth(), 4);
        player.setHealth(2.0F);
        near("SET_HEALTH_LOW_ALLOWED", player.getHealth(), 2);
        tick();
        near("ANCHOR_FOLLOWS_DAMAGE_DOWN", ceiling(), 2);
        player.heal(3);
        near("HEAL_BLOCKED_AT_LOW", player.getHealth(), 2);
    }

    private static void checkAbsorptionAndDamage() {
        player.setAbsorptionAmount(4);
        near("ABSORPTION_WRITE_ALLOWED", player.getAbsorptionAmount(), 4);
        player.heal(3);
        near("BLOCKED_HEAL_PRESERVES_ABSORPTION", player.getAbsorptionAmount(), 4);
        near("BLOCKED_HEAL_PRESERVES_HEALTH", player.getHealth(), 2);

        LivingHurtEvent hurt = new LivingHurtEvent(player, player.damageSources().generic(), 3);
        MinecraftForge.EVENT_BUS.post(hurt);
        check("HURT_EVENT_NOT_BLOCKED", !hurt.isCanceled());
        LivingDamageEvent damage = new LivingDamageEvent(player, player.damageSources().generic(), 3);
        MinecraftForge.EVENT_BUS.post(damage);
        check("DAMAGE_EVENT_NOT_BLOCKED", !damage.isCanceled());
        near("DAMAGE_EVENTS_DO_NOT_TOUCH_HEALTH", player.getHealth(), 2);
    }

    private static void checkAnchor() {
        // Activation initialises the ceiling to the current health.
        CurioConfig.BLOODBATH_ENABLED.set(false);
        tick();
        player.setHealth(10);
        CurioConfig.BLOODBATH_ENABLED.set(true);
        tick();
        near("ANCHOR_AT_CURRENT_HEALTH", ceiling(), 10);

        // Fallback: an unexpected write above the recorded ceiling is clamped back down.
        player.getPersistentData().putFloat(CEILING, 4.0F);
        tick();
        near("TICK_CLAMPS_ABOVE_CEILING", player.getHealth(), 4);
        near("TICK_CLAMP_CEILING_KEPT", ceiling(), 4);

        // Health below the old ceiling lowers the anchor; healing then cannot reach the old value.
        player.getPersistentData().putFloat(CEILING, 8.0F);
        player.setHealth(3);
        tick();
        near("ANCHOR_LOWERED_BY_DAMAGE", ceiling(), 3);
        player.setHealth(8);
        near("OLD_HEALTH_UNREACHABLE", player.getHealth(), 3);
        tick();
        near("OLD_HEALTH_STILL_UNREACHABLE", player.getHealth(), 3);
    }

    private static void checkInactiveStates() {
        // Unequip: ceiling removed; healing works again.
        slot.setStackInSlot(0, ItemStack.EMPTY);
        require("UNEQUIPPED_LOCK_INACTIVE", !BerserkCharmHandler.lockActive(player));
        tick();
        check("UNEQUIP_CLEARS_ANCHOR", !player.getPersistentData().contains(CEILING));
        inactiveHeal("UNEQUIPPED");

        // Re-equip: active again, ceiling anchored at current (healed) health.
        slot.setStackInSlot(0, charm);
        require("REEQUIPPED_LOCK_ACTIVE", BerserkCharmHandler.lockActive(player));
        tick();
        near("ANCHOR_INITIALISED_AFTER_REQUIP", ceiling(), player.getHealth());

        // Item-level toggle off.
        BerserkCharmHandler.setLockOff(charm, true);
        require("ITEM_SWITCH_OFF_LOCK_INACTIVE", !BerserkCharmHandler.lockActive(player));
        tick();
        inactiveHeal("ITEM_SWITCH_OFF");
        BerserkCharmHandler.setLockOff(charm, false);
        require("ITEM_SWITCH_ON_LOCK_ACTIVE", BerserkCharmHandler.lockActive(player));
        tick();

        // Global switch off.
        CurioConfig.BLOODBATH_ENABLED.set(false);
        require("GLOBAL_SWITCH_OFF_LOCK_INACTIVE", !BerserkCharmHandler.lockActive(player));
        tick();
        inactiveHeal("GLOBAL_SWITCH_OFF");
        CurioConfig.BLOODBATH_ENABLED.set(true);
        require("SWITCHES_RESTORED_LOCK_ACTIVE", BerserkCharmHandler.lockActive(player));
        tick();

        // Toggling resets a stale low anchor instead of clamping current health.
        player.setHealth(6);
        player.getPersistentData().putFloat(CEILING, 1.0F);
        BerserkCharmHandler.resetAnchor(player);
        check("RESET_ANCHOR_REMOVES_CEILING", !player.getPersistentData().contains(CEILING));
        tick();
        near("RESET_ANCHOR_USES_CURRENT_HEALTH", ceiling(), 6);
        near("RESET_ANCHOR_DOES_NOT_CLAMP", player.getHealth(), 6);
    }

    private static void inactiveHeal(String name) {
        player.setHealth(4);
        near(name + "_SET_HEALTH_ALLOWED", player.getHealth(), 4);
        LivingHealEvent event = new LivingHealEvent(player, 3);
        MinecraftForge.EVENT_BUS.post(event);
        check(name + "_HEAL_EVENT_ALLOWED", !event.isCanceled() && event.getAmount() > 0);
        player.heal(3);
        near(name + "_REAL_HEAL_ALLOWED", player.getHealth(), 7);
        player.getEntityData().set(healthKey, 6.0F, true);
        near(name + "_DATA_WRITE_ALLOWED", player.getHealth(), 6);
    }

    private static void checkRespawnAndMigration() {
        // Respawn event clears the anchor; first tick re-anchors at the respawn health.
        CurioConfig.BLOODBATH_ENABLED.set(false);
        tick();
        player.setHealth(9);
        CurioConfig.BLOODBATH_ENABLED.set(true);
        tick();
        player.getPersistentData().putFloat(CEILING, 1.0F);
        BerserkCharmHandler.onRespawn(new PlayerEvent.PlayerRespawnEvent(player, false));
        check("RESPAWN_CLEARS_ANCHOR", !player.getPersistentData().contains(CEILING));
        tick();
        near("RESPAWN_REANCHORS_AT_HEALTH", ceiling(), 9);

        // Dead / dying player: ceiling is cleared and health can be set upward (respawn/totem paths).
        player.setHealth(0.0F);
        tick();
        check("DEAD_CLEARS_ANCHOR", !player.getPersistentData().contains(CEILING));
        player.setHealth(player.getMaxHealth());
        near("RESPAWN_HEALTH_RESTORED", player.getHealth(), player.getMaxHealth());
        tick();
        near("REANCHOR_AFTER_RESPAWN", ceiling(), player.getMaxHealth());

        // Legacy fake-health save migration: clear old tags and restore compressed health once.
        player.setHealth(1.0F);
        CompoundTag tag = player.getPersistentData();
        tag.putFloat("bloodbath_fake", 1.0F);
        tag.putLong("bloodbath_grace_until", 999999L);
        tick();
        check("LEGACY_FAKE_TAG_REMOVED", !tag.contains("bloodbath_fake"));
        check("LEGACY_GRACE_TAG_REMOVED", !tag.contains("bloodbath_grace_until"));
        near("LEGACY_COMPRESSED_HEALTH_RESTORED", player.getHealth(), player.getMaxHealth());
        near("CEILING_REANCHORED_AFTER_MIGRATION", ceiling(), player.getMaxHealth());
        player.heal(3);
        near("HEAL_BLOCKED_AFTER_MIGRATION", player.getHealth(), player.getMaxHealth());
    }

    private static float ceiling() {
        CompoundTag tag = player.getPersistentData();
        return tag.contains(CEILING) ? tag.getFloat(CEILING) : Float.NaN;
    }

    private static void tick() {
        BerserkCharmHandler.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player));
    }

    private static boolean near(float actual, float expected) {
        return Float.isFinite(actual) && Math.abs(actual - expected) < 1.0E-4F;
    }

    private static void near(String name, float actual, float expected) {
        check(name + " actual=" + actual + " expected=" + expected, near(actual, expected));
    }

    private static void check(String name, boolean ok) {
        if (ok) passes++;
        else FAILED.add(name);
        log((ok ? "PASS " : "FAIL ") + name);
    }

    private static void require(String name, boolean ok) {
        check(name, ok);
        if (!ok) throw new IllegalStateException("prerequisite failed: " + name);
    }

    private static void abort(String stage, Throwable error) {
        FAILED.add(stage + "_ABORT " + error);
        log("ABORT stage=" + stage + " error=" + error);
        error.printStackTrace(System.out);
        finish();
    }

    private static void finish() {
        try {
            if (slot != null) slot.setStackInSlot(0, ItemStack.EMPTY);
            if (player != null) player.invalidateCaps();
        } catch (Throwable error) {
            FAILED.add("CLEANUP " + error);
            log("FAIL CLEANUP " + error);
        }
        try {
            if (savedConfig) {
                CurioConfig.BLOODBATH_ENABLED.set(oldEnabled);
                log("CONFIG_RESTORED in-memory; no ConfigValue.save calls");
            }
        } catch (Throwable error) {
            FAILED.add("RESTORE_CONFIG " + error);
            log("FAIL RESTORE_CONFIG " + error);
        } finally {
            log("RESULT pass=" + passes + " fail=" + FAILED.size()
                    + (FAILED.isEmpty() ? " ALL-PASS" : " HAS-FAIL " + FAILED));
            log("ALL-RESULT " + (FAILED.isEmpty() ? "PASS" : "FAIL"));
            if (server != null) server.halt(false);
        }
    }

    private static void log(String text) {
        System.out.println(TAG + " " + text);
    }
}
