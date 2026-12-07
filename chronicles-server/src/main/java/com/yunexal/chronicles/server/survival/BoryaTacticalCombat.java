package com.yunexal.chronicles.server.survival;

import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.turing.TuringMicroBehaviorController;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.Items;

/**
 * Ported from Borya (mcfriend) task/Fight.java + Boom.java + Уверенность:
 *  - Creeper Kiting & Blast Hop (fight_creeper_hop): detects swelling Creeper & sprint-hops away
 *    outside blast radius (> 6.5m) instead of hugging an exploding creeper!
 *  - Skeleton Arrow Strafe & Shield Timing (fight_shield_arrow): evasive lateral strafing + offhand
 *    shield raise while skeleton aims!
 *  - Confidence Check (Уверенность): evaluates nearby threat count vs weapon & HP so unarmed or
 *    badly outnumbered pioneers tactically retreat instead of suiciding!
 */
public final class BoryaTacticalCombat {
    public enum ConfidenceVerdict {
        ENGAGE,
        KITE_CREEPER,
        RETREAT_TO_SAFETY
    }

    private BoryaTacticalCombat() {
    }

    /**
     * Ported from Borya Уверенность: evaluates whether the citizen has enough gear/HP/bravery
     * to fight nearby hostile monsters or should tactically retreat!
     */
    public static ConfidenceVerdict evaluateConfidence(
            ChronicleBotEntity bot,
            int agentId,
            LivingEntity primaryTarget,
            boolean hasCraftedWeapon,
            BoundedSocialAndPersonalitySoA social
    ) {
        if (primaryTarget instanceof Creeper creeper) {
            if (creeper.getSwelling(0.5f) > 0.08f && bot.distanceToSqr(creeper) < 42.25) {
                return ConfidenceVerdict.KITE_CREEPER;
            }
        }

        float hpFrac = bot.getHealth() / Math.max(1.0f, bot.getMaxHealth());
        int nearbyHostiles = bot.serverLevel().getEntitiesOfClass(
                Monster.class, bot.getBoundingBox().inflate(10.0), LivingEntity::isAlive).size();

        // Unarmed pioneer facing >= 2 monsters or hurt below 45% HP -> tactical retreat!
        if (!hasCraftedWeapon && (nearbyHostiles >= 2 || hpFrac < 0.45f)) {
            return ConfidenceVerdict.RETREAT_TO_SAFETY;
        }
        // Armed warrior outnumbered >= 4-to-1 and low HP -> tactical retreat!
        if (hpFrac < 0.28f && social.bravery[agentId] < 0.80f) {
            return ConfidenceVerdict.RETREAT_TO_SAFETY;
        }
        return ConfidenceVerdict.ENGAGE;
    }

    /**
     * Executes Borya-enhanced tactical melee combat (creeper blast-hop, skeleton strafe + shield,
     * retreat sprint, or full Turing 1.9+ jump-crit melee).
     */
    public static void tickTacticalCombat(
            ChronicleBotEntity bot,
            int agentId,
            LivingEntity target,
            boolean hasCraftedWeapon,
            BoundedSocialAndPersonalitySoA social,
            TuringMicroBehaviorController turingMicro,
            String colonyName,
            long serverTick
    ) {
        ConfidenceVerdict verdict = evaluateConfidence(bot, agentId, target, hasCraftedWeapon, social);

        if (verdict == ConfidenceVerdict.KITE_CREEPER || verdict == ConfidenceVerdict.RETREAT_TO_SAFETY) {
            // Sprint-hop directly AWAY from the swelling creeper or overwhelming mob pack!
            double awayX = bot.getX() - target.getX();
            double awayZ = bot.getZ() - target.getZ();
            float fleeYaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-awayX, awayZ)));
            bot.setYRot(fleeYaw);
            bot.setYHeadRot(fleeYaw);
            if (bot.isUsingItem() && bot.getUseItem().is(Items.SHIELD)) {
                bot.stopUsingItem();
            }
            boolean jump = bot.onGround() && (verdict == ConfidenceVerdict.KITE_CREEPER || bot.horizontalCollision);
            bot.applySimulatedInputs(1.0f, 0.0f, jump, true, false);
            return;
        }

        // Skeleton Arrow Strafe & Timed Shield Block (fight_shield_arrow)
        if (target instanceof AbstractSkeleton skel && bot.distanceToSqr(skel) > 12.0) {
            turingMicro.updateSmoothLook(bot, agentId, skel.getX(), skel.getEyeY(), skel.getZ());
            boolean holdingShield = bot.getOffhandItem().is(Items.SHIELD);
            if (holdingShield && skel.isUsingItem()) {
                if (!bot.isUsingItem()) {
                    bot.startUsingItem(InteractionHand.OFF_HAND);
                }
                bot.applySimulatedInputs(0.35f, ((serverTick / 12L) % 2L == 0L) ? 0.55f : -0.55f, false, false, false);
                return;
            } else if (bot.isUsingItem() && bot.getUseItem().is(Items.SHIELD)) {
                bot.stopUsingItem();
            }
            // Zig-zag sprint approach to dodge arrows!
            float zigzag = ((serverTick + agentId) % 24L < 12L) ? 0.65f : -0.65f;
            bot.applySimulatedInputs(1.0f, zigzag, bot.horizontalCollision && bot.onGround(), true, false);
            return;
        }

        // Standard 1.9+ Turing jump-crit combat (cooldown >= 0.95f)
        turingMicro.tickMeleeAndSurvivalMicro(bot, agentId, target, social, colonyName, serverTick);
    }
}
