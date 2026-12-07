package com.yunexal.chronicles.server.turing;

import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.util.concurrent.ThreadLocalRandom;

/**
 * The "Turing Test" Micro-Behavior Layer (Phase 3.6 & 3.7):
 *  1. Exponentially smoothed, underdamped spring-damper yaw/pitch rotation (slight human overshoot, zero snap-aimbot),
 *  2. Strict 1.9+ combat cooldown discipline: bot.getAttackStrengthScale(0.5F) >= 0.95F,
 *  3. Descending sprint-reset critical jump-strikes (deltaMovement.y < -0.08),
 *  4. Shield blocking against incoming AbstractArrows and swelling Creepers,
 *  5. Critical HP (< 20%) cowardly panic self-burying / boxing in with blocks + eating food,
 *  6. Friendly double-crouch ("peace sign") near allied human players,
 *  7. Reaction-delayed (15-45 ticks) deterministic slot-template contextual local chat (zero LLMs).
 */
public final class TuringMicroBehaviorController {
    private final float[] yawAngularVel = new float[AgentSoARegistry.MAX_WORLD_BOTS];
    private final float[] pitchAngularVel = new float[AgentSoARegistry.MAX_WORLD_BOTS];
    private final int[] pendingChatTick = new int[AgentSoARegistry.MAX_WORLD_BOTS];
    private final String[] pendingChatText = new String[AgentSoARegistry.MAX_WORLD_BOTS];
    private final int[] peaceCrouchTicks = new int[AgentSoARegistry.MAX_WORLD_BOTS];

    private static final String[] COMBAT_TAUNTS_UK = {
            "За %s! Ні кроку назад!",
            "Ти обрав не те королівство, чужинцю!",
            "Варта, до зброї! Тут ворог!",
            "Мій клинок пам'ятатиме цей день!"
    };

    private static final String[] PANIC_CRIES_UK = {
            "Потрібне підкріплення! Мене затисли!",
            "Відступаю в укриття, перев'язую рани!",
            "Занадто сильний удар... треба перепочити!"
    };

    private static final String[] GREETINGS_UK = {
            "Вітаю мандрівника у землях %s!",
            "Мирного неба! У таверні сьогодні свіжий ель.",
            "Слава %s! Торгуєш чи просто дорогою?"
    };

    /**
     * Smooths head/body rotation via an underdamped spring-damper ODE so bots subtly overshoot
     * fast targets by 2-4 degrees and settle smoothly like human mouse input.
     */
    public void updateSmoothLook(ChronicleBotEntity bot, int agentId, double targetX, double targetY, double targetZ) {
        double dx = targetX - bot.getX();
        double dy = targetY - bot.getEyeY();
        double dz = targetZ - bot.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);

        float targetYaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        float targetPitch = (float) (-(Mth.atan2(dy, horiz) * (180.0 / Math.PI)));

        float yawErr = Mth.wrapDegrees(targetYaw - bot.getYRot());
        float pitchErr = Mth.clamp(targetPitch, -89.0f, 89.0f) - bot.getXRot();

        // Underdamped spring constants (zeta ~ 0.72 -> realistic human flick & settle)
        float stiffness = 0.28f;
        float damping = 0.62f;

        float vYaw = (yawAngularVel[agentId] + yawErr * stiffness) * damping;
        float vPitch = (pitchAngularVel[agentId] + pitchErr * stiffness) * damping;
        yawAngularVel[agentId] = vYaw;
        pitchAngularVel[agentId] = vPitch;

        float nextYaw = Mth.wrapDegrees(bot.getYRot() + Mth.clamp(vYaw, -26.0f, 26.0f));
        float nextPitch = Mth.clamp(bot.getXRot() + Mth.clamp(vPitch, -18.0f, 18.0f), -89.5f, 89.5f);

        bot.setYRot(nextYaw);
        bot.setYHeadRot(nextYaw);
        bot.setXRot(nextPitch);
    }

    /**
     * Executes 1.9+ melee combat, jump-crits, shield raises, and critical-HP panic self-burying.
     */
    public void tickMeleeAndSurvivalMicro(
            ChronicleBotEntity bot,
            int agentId,
            LivingEntity target,
            BoundedSocialAndPersonalitySoA social,
            String kingdomName,
            long serverTick
    ) {
        float hpRatio = bot.getHealth() / Math.max(1.0f, bot.getMaxHealth());

        // 1. Critical HP (< 20%) + low-to-moderate bravery -> Panic Self-Burying & Healing!
        if (hpRatio < 0.20f && social.bravery[agentId] < 0.65f) {
            executePanicSelfBuryAndEat(bot, agentId, serverTick);
            return;
        }

        // 2. Shield Reflex against airborne arrows or swelling Creepers
        if (hasOffhandShield(bot) && shouldRaiseShield(bot, target)) {
            if (!bot.isUsingItem()) {
                bot.startUsingItem(InteractionHand.OFF_HAND);
            }
            bot.applySimulatedInputs(-0.35f, 0.25f, false, false, false);
            return;
        } else if (bot.isUsingItem() && bot.getUseItem().is(Items.SHIELD)) {
            bot.stopUsingItem();
        }

        if (target == null || !target.isAlive()) {
            return;
        }

        updateSmoothLook(bot, agentId, target.getX(), target.getEyeY() - 0.15, target.getZ());

        double distSq = bot.distanceToSqr(target);
        float strafe = ((serverTick + agentId * 13L) % 40L < 20L) ? 0.45f : -0.45f;

        // Approach & jump-crit timing
        boolean wantJumpCrit = distSq <= 11.5 && bot.onGround() && bot.getAttackStrengthScale(0.5f) >= 0.82f;
        bot.applySimulatedInputs(distSq > 6.2 ? 1.0f : 0.35f, strafe, wantJumpCrit, distSq > 9.0, false);

        // Strict 1.9+ Attack Cooldown Check (>= 0.95f) + Critical Descent preference
        if (distSq <= 9.0 && bot.getAttackStrengthScale(0.5f) >= 0.95f) {
            boolean inCritWindow = !bot.onGround() && bot.getDeltaMovement().y < -0.05;
            if (inCritWindow || bot.onGround()) {
                // Sprint-reset for stronger W-tap knockback
                boolean wasSprinting = bot.isSprinting();
                if (inCritWindow && wasSprinting) {
                    bot.setSprinting(false);
                }
                bot.attack(target);
                bot.swing(InteractionHand.MAIN_HAND, true);
                if (ThreadLocalRandom.current().nextInt(35) == 0) {
                    scheduleContextualChat(agentId, serverTick,
                            String.format(COMBAT_TAUNTS_UK[ThreadLocalRandom.current().nextInt(COMBAT_TAUNTS_UK.length)], kingdomName));
                }
            }
        }
    }

    /**
     * Friendly "peace crouch" (2-3 rapid crouches) when encountering a peaceful human player nearby.
     */
    public void tickPeacefulHumanGreeting(
            ChronicleBotEntity bot,
            int agentId,
            ServerPlayer nearbyHuman,
            String kingdomName,
            long serverTick
    ) {
        if (peaceCrouchTicks[agentId] > 0) {
            int rem = peaceCrouchTicks[agentId]--;
            boolean crouchPhase = (rem % 6) < 3;
            updateSmoothLook(bot, agentId, nearbyHuman.getX(), nearbyHuman.getEyeY(), nearbyHuman.getZ());
            bot.applySimulatedInputs(0.0f, 0.0f, false, false, crouchPhase);
            return;
        }
        if (nearbyHuman.isShiftKeyDown() && ThreadLocalRandom.current().nextInt(12) == 0) {
            peaceCrouchTicks[agentId] = 18;
            scheduleContextualChat(agentId, serverTick,
                    String.format(GREETINGS_UK[ThreadLocalRandom.current().nextInt(GREETINGS_UK.length)], kingdomName));
        }
    }

    public void tickDelayedLocalChat(ChronicleBotEntity bot, int agentId, String fullName, long serverTick) {
        int due = pendingChatTick[agentId];
        if (due <= 0 || serverTick < due) {
            return;
        }
        String text = pendingChatText[agentId];
        pendingChatTick[agentId] = 0;
        pendingChatText[agentId] = null;
        if (text == null) {
            return;
        }

        Component line = Component.literal("§7[Місцевий] §e" + fullName + "§8: §f" + text);
        ServerLevel level = bot.serverLevel();
        for (ServerPlayer human : level.getServer().getPlayerList().getPlayers()) {
            if (!(human instanceof ChronicleBotEntity)
                    && human.serverLevel() == level
                    && human.distanceToSqr(bot) <= 48.0 * 48.0) {
                human.sendSystemMessage(line);
            }
        }
    }

    public void scheduleContextualChat(int agentId, long currentTick, String message) {
        if (pendingChatTick[agentId] > 0) {
            return; // Already typing a message
        }
        int humanTypingDelay = ThreadLocalRandom.current().nextInt(15, 46);
        pendingChatTick[agentId] = (int) (currentTick + humanTypingDelay);
        pendingChatText[agentId] = message;
    }

    private void executePanicSelfBuryAndEat(ChronicleBotEntity bot, int agentId, long serverTick) {
        ServerLevel level = bot.serverLevel();
        BlockPos feet = bot.blockPosition();
        // Place protective cobblestone wall / cap if exposed
        BlockPos cap = feet.above(2);
        if (level.getBlockState(cap).isAir()) {
            var inv = bot.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack s = inv.getItem(i);
                if (s.is(Items.COBBLESTONE) || s.is(Items.DIRT)) {
                    s.shrink(1);
                    level.setBlock(cap, Blocks.COBBLESTONE.defaultBlockState(), 3);
                    bot.swing(InteractionHand.MAIN_HAND, true);
                    break;
                }
            }
        }
        // Consume food/potion to recover
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(Items.COOKED_BEEF) || s.is(Items.BREAD) || s.is(Items.GOLDEN_APPLE)) {
                s.shrink(1);
                bot.heal(4.0f);
                bot.swing(InteractionHand.MAIN_HAND, true);
                break;
            }
        }
        bot.applySimulatedInputs(0.0f, 0.0f, false, false, true);
        if (ThreadLocalRandom.current().nextInt(60) == 0) {
            scheduleContextualChat(agentId, serverTick,
                    PANIC_CRIES_UK[ThreadLocalRandom.current().nextInt(PANIC_CRIES_UK.length)]);
        }
    }

    private static boolean hasOffhandShield(ChronicleBotEntity bot) {
        return bot.getOffhandItem().is(Items.SHIELD);
    }

    private static boolean shouldRaiseShield(ChronicleBotEntity bot, LivingEntity target) {
        if (target instanceof Creeper creeper && creeper.getSwelling(0.5f) > 0.15f && bot.distanceToSqr(creeper) < 36.0) {
            return true;
        }
        var arrows = bot.serverLevel().getEntitiesOfClass(AbstractArrow.class, bot.getBoundingBox().inflate(8.0),
                a -> !a.onGround() && a.getOwner() != bot);
        return !arrows.isEmpty();
    }
}
