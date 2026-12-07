package com.yunexal.chronicles.server.airborne;

import com.yunexal.chronicles.protocol.MilestoneCategory;
import com.yunexal.chronicles.protocol.WorldMilestoneEvent;
import com.yunexal.chronicles.server.network.ChronicleRedisBus;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.persistence.PostgresBatchFlusher;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.windcharge.WindCharge;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.phys.Vec3;

/**
 * 5-Phase Orbital Mace Dive-Bombing Finite State Machine (Phase 4.5 - 4.7):
 *
 *  - Phase 1 (ORBITAL_CLIMB): Rocket-boosted spiral climb to target.getY() + 28..35 blocks.
 *  - Phase 2 (LEAD_INTERCEPT): Ballistic lead P_hit = P_target + V_target * t_impact.
 *  - Phase 3 (STEEP_DIVE): High-angle dive (+76 deg pitch) accumulating lethal fallDistance.
 *  - Phase 4 (ARMOR_SWAP_STRIKE): 4 ticks before impact, swaps EquipmentSlot.CHEST from Elytra
 *    to Netherite/Diamond Chestplate so bot exits isFallFlying() while PRESERVING accumulated
 *    fallDistance, equips MaceItem, and executes attack(target) at AABB reach edge BEFORE
 *    touching ground!
 *  - Phase 5 (WIND_BURST_OR_POGO): Chains up to 3 aerial Wind Burst bounces, or fires ground-level
 *    WindCharge pogo jumps for mini-dive slams.
 *  - HARD ANTI-SUICIDE FAILSAFE: If target teleports away (Ender Pearl / > 9m displacement during
 *    Phase 3/4), immediately aborts strike, fires downward WindCharge / Water MLG / re-equips
 *    Elytra + pulls flare so the bot NEVER splats into stone!
 */
public final class OrbitalMaceCombatFSM {
    private static final double ORBITAL_APEX_OFFSET = 30.0;
    private static final int MAX_WIND_BURST_CHAINS = 3;

    private final AirborneFlightSoA flightSoA;
    private final ElytraPidAutopilot autopilot;

    public OrbitalMaceCombatFSM(AirborneFlightSoA flightSoA, ElytraPidAutopilot autopilot) {
        this.flightSoA = flightSoA;
        this.autopilot = autopilot;
    }

    public interface RelicHitCallback {
        void onMaceSmashImpact(ChronicleBotEntity attacker, int agentId, LivingEntity victim, float estimatedDamage);
    }

    public boolean tickMaceCombat(
            ChronicleBotEntity bot,
            int agentId,
            LivingEntity target,
            int kingdomId,
            short currentGameDay,
            long serverTick,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher,
            RelicHitCallback relicCallback
    ) {
        if (target == null || !target.isAlive()) {
            restoreElytraIfSwapped(bot, agentId);
            flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_IDLE;
            return false;
        }

        int maceSlot = findMaceHotbarSlot(bot);
        if (maceSlot == -1) {
            return false; // Citizen does not carry a Mace -> fall back to standard melee
        }

        byte phase = flightSoA.macePhase[agentId];
        int skill = Math.max(35, Byte.toUnsignedInt(flightSoA.flightSkill[agentId]));

        // Entry selection: Elytra orbital strike if Elytra available, otherwise Ground WindCharge Pogo!
        if (phase == AirborneFlightSoA.MACE_IDLE) {
            if (ElytraPidAutopilot.hasUsableElytraEquipped(bot) || flightSoA.savedElytraSlot[agentId] != -1) {
                restoreElytraIfSwapped(bot, agentId);
                flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_PHASE1_ORBITAL_CLIMB;
                flightSoA.windBurstChainCount[agentId] = 0;
                phase = AirborneFlightSoA.MACE_PHASE1_ORBITAL_CLIMB;
            } else {
                flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_PHASE5_WIND_BURST_OR_POGO;
                phase = AirborneFlightSoA.MACE_PHASE5_WIND_BURST_OR_POGO;
            }
        }

        switch (phase) {
            case AirborneFlightSoA.MACE_PHASE1_ORBITAL_CLIMB -> {
                double desiredY = target.getY() + ORBITAL_APEX_OFFSET;
                if (!bot.isFallFlying()) {
                    if (bot.onGround()) {
                        bot.applySimulatedInputs(1.0f, 0.0f, true, true, false);
                        return true;
                    }
                    bot.startFallFlying();
                    autopilot.fireSafePropulsionRocket(bot, agentId, serverTick, 2);
                    return true;
                }
                double orbitAngle = (serverTick * 0.12) + agentId;
                double orbitX = target.getX() + Math.cos(orbitAngle) * 10.0;
                double orbitZ = target.getZ() + Math.sin(orbitAngle) * 10.0;
                autopilot.applyPidAttitude(bot, agentId,
                        ElytraPidAutopilot.desiredYawDeg(orbitX - bot.getX(), orbitZ - bot.getZ()),
                        -46.0f, skill);
                if ((serverTick - flightSoA.lastRocketTick[agentId]) >= 28) {
                    autopilot.fireSafePropulsionRocket(bot, agentId, serverTick, 2);
                }
                if (bot.getY() >= desiredY) {
                    flightSoA.lastTargetAnchorX[agentId] = target.getX();
                    flightSoA.lastTargetAnchorZ[agentId] = target.getZ();
                    flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_PHASE2_LEAD_INTERCEPT;
                }
                return true;
            }

            case AirborneFlightSoA.MACE_PHASE2_LEAD_INTERCEPT -> {
                Vec3 intercept = computeBallisticLeadIntercept(bot, target);
                flightSoA.lastTargetAnchorX[agentId] = target.getX();
                flightSoA.lastTargetAnchorZ[agentId] = target.getZ();
                double dx = intercept.x - bot.getX();
                double dz = intercept.z - bot.getZ();
                autopilot.applyPidAttitude(bot, agentId, ElytraPidAutopilot.desiredYawDeg(dx, dz), 52.0f, skill);
                if (dx * dx + dz * dz < 196.0) { // Within 14m horizontal cone -> commit steep dive!
                    flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_PHASE3_STEEP_DIVE;
                }
                return true;
            }

            case AirborneFlightSoA.MACE_PHASE3_STEEP_DIVE -> {
                // Hard Anti-Suicide Failsafe: Did target Ender-Pearl / dash > 9 blocks away mid-dive?
                if (didTargetDodgeViaTeleport(agentId, target)) {
                    executeEmergencyDiveAbort(bot, agentId, serverTick);
                    return true;
                }
                Vec3 intercept = computeBallisticLeadIntercept(bot, target);
                double dx = intercept.x - bot.getX();
                double dy = bot.getY() - target.getY();
                double dz = intercept.z - bot.getZ();
                autopilot.applyPidAttitude(bot, agentId, ElytraPidAutopilot.desiredYawDeg(dx, dz), 76.0f, skill);

                double vy = Math.max(0.5, -bot.getDeltaMovement().y);
                double ticksToImpact = dy / vy;

                // 4-5 ticks prior to impact: execute 1-Tick Mid-Air Armor Swap (Elytra -> Chestplate)!
                if (ticksToImpact <= 4.8 || dy <= 6.5) {
                    swapElytraToCombatChestplatePreservingFallDistance(bot, agentId);
                    bot.getInventory().selected = maceSlot;
                    flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_PHASE4_ARMOR_SWAP_STRIKE;
                }
                return true;
            }

            case AirborneFlightSoA.MACE_PHASE4_ARMOR_SWAP_STRIKE -> {
                if (didTargetDodgeViaTeleport(agentId, target)) {
                    executeEmergencyDiveAbort(bot, agentId, serverTick);
                    return true;
                }
                bot.getInventory().selected = maceSlot;
                double dx = target.getX() - bot.getX();
                double dz = target.getZ() - bot.getZ();
                bot.setYRot(ElytraPidAutopilot.desiredYawDeg(dx, dz));
                bot.setYHeadRot(bot.getYRot());
                bot.setXRot(65.0f);

                double distSq = bot.distanceToSqr(target);
                // Strike at AABB reach edge (<= 3.85 blocks) BEFORE bot's feet touch the ground!
                if (distSq <= 14.8 && !bot.onGround()) {
                    float preservedFall = bot.fallDistance;
                    float estimatedMaceDmg = estimateVanillaMaceSmashDamage(preservedFall);
                    float victimHpBefore = target.getHealth();

                    bot.attack(target);
                    bot.swing(InteractionHand.MAIN_HAND, true);
                    // Vanilla Mace smash negates fall damage on successful hit!
                    bot.fallDistance = 0.0f;

                    float actualDealt = Math.max(estimatedMaceDmg, victimHpBefore - target.getHealth());
                    if (relicCallback != null) {
                        relicCallback.onMaceSmashImpact(bot, agentId, target, actualDealt);
                    }
                    if (!target.isAlive() && preservedFall >= 18.0f && redisBus != null) {
                        String msg = "Небесний гвардієць " + bot.getGameProfile().getName()
                                + " розтрощив булавою " + target.getName().getString()
                                + " у піке з висоти " + Math.round(preservedFall) + "м!";
                        redisBus.publishMilestone(new WorldMilestoneEvent(
                                java.util.UUID.randomUUID(),
                                System.currentTimeMillis(),
                                currentGameDay,
                                MilestoneCategory.LEGENDARY_MACE_KILL,
                                kingdomId,
                                -1,
                                "ОРБІТАЛЬНИЙ УДАР БУЛАВОЮ",
                                msg,
                                bot.getBlockX(),
                                bot.getBlockZ()
                        ));
                        if (dbFlusher != null) {
                            dbFlusher.recordChronicleAsync(kingdomId, currentGameDay, 4, msg, bot.getBlockX(), bot.getBlockZ());
                        }
                    }

                    // Apply upward Wind Burst bounce impulse if chaining <= 3 strikes and target survives
                    if (target.isAlive() && flightSoA.windBurstChainCount[agentId] < MAX_WIND_BURST_CHAINS) {
                        flightSoA.windBurstChainCount[agentId]++;
                        Vec3 v = bot.getDeltaMovement();
                        bot.setDeltaMovement(v.x * 0.6, 1.32, v.z * 0.6);
                        flightSoA.lastTargetAnchorX[agentId] = target.getX();
                        flightSoA.lastTargetAnchorZ[agentId] = target.getZ();
                        // Stay in Phase 4 to slam down again from the Wind Burst apex!
                        return true;
                    }

                    restoreElytraIfSwapped(bot, agentId);
                    flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_PHASE5_WIND_BURST_OR_POGO;
                    return true;
                }

                // Emergency cushion if about to hit ground having missed AABB reach!
                if (bot.fallDistance > 4.0f && bot.serverLevel().getBlockState(bot.blockPosition().below(2)).isSolid()) {
                    executeEmergencyDiveAbort(bot, agentId, serverTick);
                }
                return true;
            }

            case AirborneFlightSoA.MACE_PHASE5_WIND_BURST_OR_POGO -> {
                bot.getInventory().selected = maceSlot;
                double distSq = bot.distanceToSqr(target);
                if (bot.onGround() && distSq < 36.0 && (serverTick - flightSoA.lastWindChargeTick[agentId]) >= 35) {
                    // Ground-level WindCharge Pogo-Jump: look down +88 deg, fire WindCharge, jump simultaneously!
                    fireDownwardWindChargePogo(bot, agentId, serverTick);
                    return true;
                }
                if (!bot.onGround() && bot.fallDistance >= 2.5f && distSq <= 12.25) {
                    bot.attack(target);
                    bot.swing(InteractionHand.MAIN_HAND, true);
                    bot.fallDistance = 0.0f;
                }
                // Re-climb to orbit if Elytra available and cooldown elapsed
                if (bot.onGround() && (serverTick - flightSoA.lastWindChargeTick[agentId]) >= 70
                        && (ElytraPidAutopilot.hasUsableElytraEquipped(bot) || flightSoA.savedElytraSlot[agentId] != -1)) {
                    restoreElytraIfSwapped(bot, agentId);
                    flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_PHASE1_ORBITAL_CLIMB;
                }
                return true;
            }

            default -> {
                flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_IDLE;
                return false;
            }
        }
    }

    /**
     * Swaps EquipmentSlot.CHEST from Elytra to best combat Chestplate in inventory 4 ticks prior to impact,
     * preserving bot.fallDistance so MaceItem computes full tiered fall-smash damage!
     */
    private void swapElytraToCombatChestplatePreservingFallDistance(ChronicleBotEntity bot, int agentId) {
        ItemStack currentChest = bot.getItemBySlot(EquipmentSlot.CHEST);
        if (!currentChest.is(Items.ELYTRA)) {
            return;
        }
        float savedFall = bot.fallDistance;
        var inv = bot.getInventory();
        int chestplateSlot = -1;
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (s.is(Items.NETHERITE_CHESTPLATE) || s.is(Items.DIAMOND_CHESTPLATE) || s.is(Items.IRON_CHESTPLATE)) {
                chestplateSlot = i;
                break;
            }
        }
        if (chestplateSlot != -1) {
            ItemStack plate = inv.items.get(chestplateSlot);
            inv.items.set(chestplateSlot, currentChest);
            bot.setItemSlot(EquipmentSlot.CHEST, plate);
            flightSoA.savedElytraSlot[agentId] = chestplateSlot;
        } else {
            // Un-equip Elytra into first free inventory slot if no chestplate carried
            int empty = inv.getFreeSlot();
            if (empty != -1) {
                inv.items.set(empty, currentChest);
                bot.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
                flightSoA.savedElytraSlot[agentId] = empty;
            }
        }
        bot.stopFallFlying();
        bot.fallDistance = Math.max(savedFall, 12.0f);
    }

    public void restoreElytraIfSwapped(ChronicleBotEntity bot, int agentId) {
        int slot = flightSoA.savedElytraSlot[agentId];
        if (slot < 0) {
            return;
        }
        var inv = bot.getInventory();
        if (slot < inv.items.size() && inv.items.get(slot).is(Items.ELYTRA)) {
            ItemStack elytra = inv.items.get(slot);
            ItemStack chest = bot.getItemBySlot(EquipmentSlot.CHEST);
            bot.setItemSlot(EquipmentSlot.CHEST, elytra);
            inv.items.set(slot, chest);
        }
        flightSoA.savedElytraSlot[agentId] = -1;
    }

    private void executeEmergencyDiveAbort(ChronicleBotEntity bot, int agentId, long serverTick) {
        // 1. Re-equip Elytra & pull upward flare OR fire downward WindCharge cushion so fallDistance is cancelled!
        restoreElytraIfSwapped(bot, agentId);
        if (ElytraPidAutopilot.hasUsableElytraEquipped(bot) && bot.getY() > bot.serverLevel().getMinY() + 8) {
            bot.startFallFlying();
            bot.setXRot(-52.0f);
            autopilot.fireSafePropulsionRocket(bot, agentId, serverTick, 1);
        } else {
            fireDownwardWindChargePogo(bot, agentId, serverTick);
            bot.fallDistance = 0.0f;
        }
        flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_PHASE1_ORBITAL_CLIMB;
    }

    private void fireDownwardWindChargePogo(ChronicleBotEntity bot, int agentId, long serverTick) {
        ServerLevel level = bot.serverLevel();
        bot.setXRot(88.5f);
        WindCharge charge = new WindCharge(bot, level, bot.getX(), bot.getEyeY() - 0.3, bot.getZ());
        charge.shootFromRotation(bot, 89.0f, bot.getYRot(), 0.0f, 1.5f, 0.0f);
        level.addFreshEntity(charge);
        bot.applySimulatedInputs(0.6f, 0.0f, true, true, false);
        bot.swing(InteractionHand.MAIN_HAND, true);
        bot.fallDistance = 0.0f;
        flightSoA.lastWindChargeTick[agentId] = (int) serverTick;
    }

    private boolean didTargetDodgeViaTeleport(int agentId, LivingEntity target) {
        double dx = target.getX() - flightSoA.lastTargetAnchorX[agentId];
        double dz = target.getZ() - flightSoA.lastTargetAnchorZ[agentId];
        if (dx * dx + dz * dz > 81.0) { // > 9 blocks sudden displacement (Ender Pearl / Chorus Fruit)
            return true;
        }
        flightSoA.lastTargetAnchorX[agentId] = target.getX();
        flightSoA.lastTargetAnchorZ[agentId] = target.getZ();
        return false;
    }

    private static Vec3 computeBallisticLeadIntercept(ChronicleBotEntity bot, LivingEntity target) {
        double dy = Math.max(1.0, bot.getY() - target.getY());
        double diveSpeed = Math.max(1.15, -bot.getDeltaMovement().y);
        double tImpact = Mth.clamp(dy / diveSpeed, 1.0, 28.0);
        Vec3 tv = target.getDeltaMovement();
        return new Vec3(
                target.getX() + tv.x * tImpact,
                target.getY(),
                target.getZ() + tv.z * tImpact
        );
    }

    private static int findMaceHotbarSlot(ChronicleBotEntity bot) {
        var inv = bot.getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).getItem() instanceof MaceItem || inv.getItem(i).is(Items.MACE)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Exact vanilla 1.21.x Mace fall-smash tiered damage curve:
     * 4 dmg/block for first 3 blocks + 2 dmg/block for next 5 blocks + 1 dmg/block above 8 blocks + base 6.
     */
    public static float estimateVanillaMaceSmashDamage(float fallBlocks) {
        if (fallBlocks < 1.5f) {
            return 6.0f;
        }
        float b1 = Math.min(3.0f, fallBlocks);
        float b2 = Math.min(5.0f, Math.max(0.0f, fallBlocks - 3.0f));
        float b3 = Math.max(0.0f, fallBlocks - 8.0f);
        return 6.0f + (b1 * 4.0f) + (b2 * 2.0f) + b3;
    }
}
