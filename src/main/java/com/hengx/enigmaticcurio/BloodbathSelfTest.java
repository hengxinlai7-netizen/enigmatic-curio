package com.hengx.enigmaticcurio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.mojang.authlib.GameProfile;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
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
 * provider or network connection. Player END ticks are delivered explicitly to
 * the production handler from real server ticks; grace uses real world gameTime.
 * Tests inventory/effects, not cursed-item equip permissions, client HUD, login
 * packets or the complete death/respawn network lifecycle. Fatal thresholds are
 * arithmetic-only: an unconnected player never enters ServerPlayer.die().
 */
public final class BloodbathSelfTest {
    private static final String TAG = "[BloodbathSelfTest]";
    private static final List<String> FAILED = new ArrayList<>();
    private static boolean registered, running, savedConfig;
    private static MinecraftServer server;
    private static ServerPlayer player;
    private static IDynamicStackHandler slot;
    private static ItemStack charm;
    private static EntityDataAccessor<Float> healthKey;
    private static int passes, serverTicks, respawnRound;
    private static long graceStart, lastGraceTime = Long.MIN_VALUE;
    private static String oldMode;
    private static double oldFixed, oldPercent, oldLegacy;
    private static boolean oldEnabled;

    private BloodbathSelfTest() {}

    public static void register() {
        if (registered || !"bloodbath".equals(System.getProperty("enigmaticcurio.selftest", ""))) return;
        registered = true;
        MinecraftForge.EVENT_BUS.addListener(BloodbathSelfTest::onServerStarted);
        MinecraftForge.EVENT_BUS.addListener(BloodbathSelfTest::onServerTick);
        log("REGISTERED mode=bloodbath real-ServerPlayer Curios event-bus health-writes");
    }

    private static void onServerStarted(ServerStartedEvent event) {
        server = event.getServer();
        running = true;
        try {
            snapshotConfig();
            require("DEPENDENCY_CURIOS", ModList.get().isLoaded("curios"));
            require("DEPENDENCY_ENIGMATIC_LEGACY", ModList.get().isLoaded("enigmaticlegacy"));
            CurioConfig.BLOODBATH_ENABLED.set(true);
            CurioConfig.BLOODBATH_LOCK_VALUE.set(1.0D);
            ServerLevel level = server.overworld();
            require("OVERWORLD_AVAILABLE", level != null);
            player = new ServerPlayer(server, level,
                    new GameProfile(UUID.randomUUID(), "bloodbath_selftest"));
            require("REAL_SERVER_PLAYER", player.getClass() == ServerPlayer.class);
            require("PLAYER_HEALTH_BRIDGE_APPLIED", player instanceof BloodbathPlayerHealthAccess);
            require("MAX_HEALTH_ATTRIBUTE", player.getAttribute(Attributes.MAX_HEALTH) != null);
            healthKey = BloodbathHealthKey.enigmaticcurio$healthAccessor();
            require("HEALTH_ACCESSOR_APPLIED", healthKey != null);
            attachAndEquip();
            checkLimits();
            checkHealingAndWrites();
            checkAbsorptionAndDamage();
            checkInactiveHealing();
            checkWatchdog();
            startRespawnRound();
        } catch (Throwable error) {
            abort("START", error);
        }
    }

    private static void snapshotConfig() {
        oldMode = BloodbathConfig.MODE.get();
        oldFixed = BloodbathConfig.FIXED_VALUE.get();
        oldPercent = BloodbathConfig.PERCENT.get();
        oldLegacy = CurioConfig.BLOODBATH_LOCK_VALUE.get();
        oldEnabled = CurioConfig.BLOODBATH_ENABLED.get();
        savedConfig = true;
    }

    private static void attachAndEquip() {
        // Entity construction runs Forge capability attachment. Missing real
        // capability or slot is a failed prerequisite, never a test-only fallback.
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
        log("EQUIPPED slot=" + slotId + " index=0 via-real-Curios-inventory");
    }

    private static void configure(String mode, double amount, float maxHealth) {
        BloodbathConfig.MODE.set(mode);
        if ("percent".equals(mode)) BloodbathConfig.PERCENT.set(amount);
        else BloodbathConfig.FIXED_VALUE.set(amount);
        player.getAttribute(Attributes.MAX_HEALTH).setBaseValue(maxHealth);
        player.getPersistentData().remove("bloodbath_grace_until");
        player.getPersistentData().remove("bloodbath_grace_pending");
        player.setAbsorptionAmount(0);
        BerserkCharmHandler.resetFakeHealth(player);
    }

    private static void checkLimits() {
        limit("FIXED_1_MAX_20", "fixed", 1, 20, 1);
        limit("FIXED_8_MAX_20", "fixed", 8, 20, 8);
        limit("FIXED_ABOVE_MAX", "fixed", 500, 20, 20);
        limit("PERCENT_10_MAX_20", "percent", 10, 20, 2);
        limit("PERCENT_10_MAX_200", "percent", 10, 200, 20);
        limit("PERCENT_100_MAX_200", "percent", 100, 200, 200);
        limit("PERCENT_MINIMUM_HALF", "percent", 0.001, 20, 0.5F);
        configure("fixed", 1, 20);
        CurioConfig.BLOODBATH_LOCK_VALUE.set(6.0D);
        BerserkCharmHandler.resetFakeHealth(player);
        near("LEGACY_FIXED_COMPATIBILITY", player.getHealth(), 6);
        CurioConfig.BLOODBATH_LOCK_VALUE.set(1.0D);
        configure("fixed", 8, 20);
    }

    private static void limit(String name, String mode, double amount, float maxHealth, float expected) {
        configure(mode, amount, maxHealth);
        near(name + "_ACTUAL_MAX", player.getMaxHealth(), maxHealth);
        near(name + "_LIMIT", BerserkCharmHandler.lockValue(player), expected);
        near(name + "_FAKE", BerserkCharmHandler.fakeHealth(player), expected);
        near(name + "_REAL", player.getHealth(), expected);
        check(name + "_ALIVE", player.isAlive() && !player.isDeadOrDying());
    }

    private static void checkHealingAndWrites() {
        configure("fixed", 8, 20);
        player.tickCount = 0;
        check("NEW_PLAYER_NO_100_TICK_BYPASS", BerserkCharmHandler.barActive(player));
        BerserkCharmHandler.setFakeHealth(player, 4);
        LivingHealEvent heal = new LivingHealEvent(player, 3);
        MinecraftForge.EVENT_BUS.post(heal);
        check("HEAL_EVENT_CANCELED", heal.isCanceled());
        near("HEAL_EVENT_ZERO_AMOUNT", heal.getAmount(), 0);
        player.heal(3);
        bars("REAL_HEAL_BLOCKED", 4, 4);
        writeAttempt("SET_HEALTH_HIGH", () -> player.setHealth(19));
        writeAttempt("SET_HEALTH_LOW", () -> player.setHealth(0.25F));
        writeAttempt("SET_HEALTH_ZERO", () -> player.setHealth(0));
        writeAttempt("DATA_SET_HIGH", () -> player.getEntityData().set(healthKey, 19.0F));
        writeAttempt("DATA_SET_LOW", () -> player.getEntityData().set(healthKey, 0.25F));
        writeAttempt("DATA_FORCE_FALSE_HIGH", () -> player.getEntityData().set(healthKey, 19.0F, false));
        writeAttempt("DATA_FORCE_FALSE_LOW", () -> player.getEntityData().set(healthKey, 0.25F, false));
        writeAttempt("DATA_FORCE_TRUE_HIGH", () -> player.getEntityData().set(healthKey, 19.0F, true));
        writeAttempt("DATA_FORCE_TRUE_LOW", () -> player.getEntityData().set(healthKey, 0.25F, true));
        writeAttempt("DATA_FORCE_TRUE_ZERO", () -> player.getEntityData().set(healthKey, 0.0F, true));
        BerserkCharmHandler.setHealthFromBloodbath(player, 3);
        near("INTERNAL_PLAYER_BRIDGE_LOW_ALLOWED", player.getHealth(), 3);
        BerserkCharmHandler.setHealthFromBloodbath(player, 9);
        near("INTERNAL_PLAYER_BRIDGE_HIGH_ALLOWED", player.getHealth(), 9);
        near("INTERNAL_BRIDGE_DOES_NOT_REFILL_FAKE", BerserkCharmHandler.fakeHealth(player), 4);
        check("INTERNAL_SCOPE_CLOSED", BerserkCharmHandler.shouldInterceptExternalHealthWrite(player));
        player.setHealth(15);
        bars("EXTERNAL_WRITE_AFTER_INTERNAL_SCOPE", 4, 4);
    }

    private static void writeAttempt(String name, Runnable write) {
        BerserkCharmHandler.setHealthFromBloodbath(player, 4);
        write.run();
        bars(name, 4, 4);
        near(name + "_SYNC_DATA", player.getEntityData().get(healthKey), 4);
        check(name + "_ALIVE", player.isAlive() && !player.isDeadOrDying());
    }

    private static void checkAbsorptionAndDamage() {
        configure("fixed", 8, 20);
        player.setAbsorptionAmount(4);
        near("ABSORPTION_DIRECT_WRITE_ALLOWED", player.getAbsorptionAmount(), 4);
        player.heal(3);
        near("BLOCKED_HEAL_PRESERVES_ABSORPTION", player.getAbsorptionAmount(), 4);
        LivingHurtEvent preArmor = new LivingHurtEvent(player, player.damageSources().generic(), 3);
        MinecraftForge.EVENT_BUS.post(preArmor);
        check("DAMAGE_NOT_CANCELED_BEFORE_ARMOR", !preArmor.isCanceled());
        check("DAMAGE_PRE_ARMOR_AMOUNT_VALID", Float.isFinite(preArmor.getAmount())
                && preArmor.getAmount() > 0 && preArmor.getAmount() <= 3);
        BerserkCharmHandler.setFakeHealth(player, 4);
        BerserkCharmHandler.onLogin(new PlayerEvent.PlayerLoggedInEvent(player));
        bars("LOGIN_PRESERVES_DAMAGED_FAKE", 4, 4);
        configure("fixed", 8, 20);
        // Model vanilla's post-mitigation LivingDamageEvent: 3 raw damage spends 3 of 4 absorption.
        player.setAbsorptionAmount(1);
        LivingDamageEvent absorbed = damageEvent(0);
        check("FULLY_ABSORBED_DAMAGE_PASSES", !absorbed.isCanceled());
        near("DAMAGE_GOLD_FIRST", player.getAbsorptionAmount(), 1);
        bars("DAMAGE_NO_FAKE_LOSS_WHILE_GOLD_REMAINS", 8, 8);
        // One remaining absorption point is already gone when LivingDamageEvent receives 2 overflow.
        player.setAbsorptionAmount(0);
        LivingDamageEvent overflow = damageEvent(2);
        check("DAMAGE_OVERFLOW_EVENT_CANCELED", overflow.isCanceled());
        near("DAMAGE_GOLD_NOT_DOUBLE_CONSUMED", player.getAbsorptionAmount(), 0);
        bars("DAMAGE_TWO_OVERFLOW_TO_FAKE_IMMEDIATE", 6, 6);
        player.heal(3);
        bars("DAMAGE_FAKE_NOT_HEALABLE", 6, 6);
        damageEvent(1);
        bars("DAMAGE_WITHOUT_GOLD_TO_FAKE", 5, 5);
        player.setAbsorptionAmount(7);
        player.getEntityData().set(healthKey, 19.0F, true);
        near("GUARDED_HEALTH_WRITE_PRESERVES_GOLD", player.getAbsorptionAmount(), 7);
        bars("GUARDED_HEALTH_WRITE_PRESERVES_DAMAGED_FAKE", 5, 5);
        BloodbathDamage.Split fatal = BloodbathDamage.split(2, 7);
        check("FATAL_SPLIT_EXACT_THRESHOLD_ARITHMETIC_ONLY",
                near(fatal.absorbed, 2) && near(fatal.overflow, 5)
                && BloodbathDamage.isFatal(5, fatal.overflow)
                && near(BloodbathDamage.after(5, fatal.overflow), 0));
        check("FATAL_SPLIT_ABOVE_THRESHOLD_ARITHMETIC_ONLY", BloodbathDamage.isFatal(5, 6));
        check("NONFATAL_SPLIT_ARITHMETIC_ONLY", !BloodbathDamage.isFatal(5, 4));
        log("SCOPE fatal arithmetic only; no unconnected ServerPlayer.die() invocation");
    }

    private static LivingDamageEvent damageEvent(float amount) {
        LivingDamageEvent event = new LivingDamageEvent(player, player.damageSources().generic(), amount);
        MinecraftForge.EVENT_BUS.post(event);
        return event;
    }

    private static void checkInactiveHealing() {
        configure("fixed", 8, 20);
        slot.setStackInSlot(0, ItemStack.EMPTY);
        require("UNEQUIPPED_LOCK_INACTIVE", !BerserkCharmHandler.lockActive(player));
        inactiveHeal("UNEQUIPPED");
        slot.setStackInSlot(0, charm);
        require("REEQUIPPED_LOCK_ACTIVE", BerserkCharmHandler.lockActive(player));
        BerserkCharmHandler.setLockOff(charm, true);
        require("ITEM_SWITCH_OFF_LOCK_INACTIVE", !BerserkCharmHandler.lockActive(player));
        inactiveHeal("ITEM_SWITCH_OFF");
        BerserkCharmHandler.setLockOff(charm, false);
        CurioConfig.BLOODBATH_ENABLED.set(false);
        require("GLOBAL_SWITCH_OFF_LOCK_INACTIVE", !BerserkCharmHandler.lockActive(player));
        inactiveHeal("GLOBAL_SWITCH_OFF");
        CurioConfig.BLOODBATH_ENABLED.set(true);
        require("SWITCHES_RESTORED_LOCK_ACTIVE", BerserkCharmHandler.lockActive(player));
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

    private static void checkWatchdog() {
        configure("fixed", 8, 20);
        BerserkCharmHandler.setHealthFromBloodbath(player, 9);
        boolean untouched = true;
        for (int tick = 1; tick < 20; tick++) {
            player.tickCount = tick;
            playerEndTick();
            untouched &= near(player.getHealth(), 9);
        }
        check("WATCHDOG_TICKS_1_TO_19_NO_HEALTH_CORRECTION", untouched);
        player.tickCount = 20;
        playerEndTick();
        bars("WATCHDOG_TICK_20_CORRECTS", 8, 8);
        player.tickCount = 0;
    }

    private static void startRespawnRound() {
        configure("fixed", 8, 20);
        ++respawnRound;
        player.tickCount = 0;
        // Stale zero fake NBT, not zero real health or an actual death.
        player.getPersistentData().putFloat("bloodbath_fake", 0);
        BerserkCharmHandler.safeRespawn(player);
        graceStart = player.level().getGameTime();
        lastGraceTime = Long.MIN_VALUE;
        String name = "RESPAWN_" + respawnRound;
        check(name + "_GRACE_STARTS_IMMEDIATELY", BerserkCharmHandler.inGrace(player));
        bars(name + "_FULL_REAL_AND_COMPRESSED_FAKE", 20, 8);
        check(name + "_ALIVE_AFTER_STALE_ZERO_FAKE", player.isAlive() && !player.isDeadOrDying());
        check(name + "_GUARD_SUSPENDED", !BerserkCharmHandler.shouldInterceptExternalHealthWrite(player));
        player.setHealth(10);
        player.heal(2);
        near(name + "_REAL_HEAL_DURING_GRACE", player.getHealth(), 12);
        BerserkCharmHandler.setHealthFromBloodbath(player, 20);
        LivingAttackEvent attack = new LivingAttackEvent(player, player.damageSources().generic(), 1);
        MinecraftForge.EVENT_BUS.post(attack);
        check(name + "_ATTACK_CANCELED_DURING_GRACE", attack.isCanceled());
        LivingDamageEvent hurt = damageEvent(1);
        check(name + "_DAMAGE_CANCELED_DURING_GRACE", hurt.isCanceled() && near(hurt.getAmount(), 0));
        bars(name + "_GRACE_EVENTS_PRESERVE_BARS", 20, 8);
    }

    private static void onServerTick(TickEvent.ServerTickEvent event) {
        if (!running || event.phase != TickEvent.Phase.END || respawnRound == 0) return;
        try {
            if (++serverTicks > 100) throw new IllegalStateException("grace stages exceeded 100 server ticks");
            long elapsed = player.level().getGameTime() - graceStart;
            if (elapsed == lastGraceTime) return;
            lastGraceTime = elapsed;
            require("RESPAWN_" + respawnRound + "_WORLD_TIME_CONTIGUOUS", elapsed >= 0 && elapsed <= 20);
            // Deadline is deliberately off the watchdog cadence and below age 100.
            player.tickCount = (int) elapsed + 3;
            playerEndTick();
            String name = "RESPAWN_" + respawnRound + "_ELAPSED_" + elapsed;
            if (elapsed < 20) {
                check(name + "_STILL_IN_GRACE", BerserkCharmHandler.inGrace(player));
                bars(name + "_BARS", 20, 8);
                check(name + "_ALIVE", player.isAlive() && !player.isDeadOrDying());
                return;
            }
            check(name + "_GRACE_ENDS_AT_20", !BerserkCharmHandler.inGrace(player));
            check(name + "_BAR_ACTIVE_BEFORE_100_PLAYER_TICKS", BerserkCharmHandler.barActive(player));
            bars(name + "_IMMEDIATE_PRESSURE_OFF_WATCHDOG_CADENCE", 8, 8);
            player.heal(3);
            player.setHealth(20);
            bars(name + "_GUARDS_RESUME", 8, 8);
            check(name + "_ALIVE_NO_ZERO_LOOP", player.isAlive() && !player.isDeadOrDying());
            if (respawnRound < 3) startRespawnRound();
            else finish();
        } catch (Throwable error) {
            abort("TICK", error);
        }
    }

    private static void playerEndTick() {
        BerserkCharmHandler.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player));
    }

    private static void bars(String name, float real, float fake) {
        near(name + "_REAL", player.getHealth(), real);
        near(name + "_FAKE", BerserkCharmHandler.fakeHealth(player), fake);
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
        running = false;
        try {
            if (slot != null) slot.setStackInSlot(0, ItemStack.EMPTY);
            if (player != null) player.invalidateCaps();
        } catch (Throwable error) {
            FAILED.add("CLEANUP " + error);
            log("FAIL CLEANUP " + error);
        }
        try {
            if (savedConfig) {
                BloodbathConfig.MODE.set(oldMode);
                BloodbathConfig.FIXED_VALUE.set(oldFixed);
                BloodbathConfig.PERCENT.set(oldPercent);
                CurioConfig.BLOODBATH_LOCK_VALUE.set(oldLegacy);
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
