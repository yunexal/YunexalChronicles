package com.yunexal.chronicles.server.airborne;

import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.persistence.PostgresBatchFlusher;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 3D Elytra Flight Autopilot (Phase 4.1 - 4.4):
 *  - Dual-axis PID heading & pitch controller with integral anti-windup,
 *  - Energy-conserving Phugoid Wave Gliding (-38 deg dive -> +32 deg pull-up),
 *  - Strictly zero-explosion FireworkRocketEntity boosts (Fireworks(duration, List.of())),
 *  - 3-Ray Voxel Obstacle Avoidance Radar (level.clip forward, -25 deg left, +25 deg right),
 *  - Stall-breaking Landing Flare (+55 deg pitch pull-up),
 *  - Novice Flight Skill Errors (flightSkill < 20 -> Gaussian turbulence, delayed radar, roof-crash chronicles).
 */
public final class ElytraPidAutopilot {
    private static final float KP_YAW = 0.42f;
    private static final float KI_YAW = 0.015f;
    private static final float KD_YAW = 0.18f;

    private static final float KP_PITCH = 0.36f;
    private static final float KI_PITCH = 0.010f;
    private static final float KD_PITCH = 0.14f;

    private final AirborneFlightSoA flightSoA;

    public ElytraPidAutopilot(AirborneFlightSoA flightSoA) {
        this.flightSoA = flightSoA;
    }

    /**
     * Initiates takeoff or maintains cruise/glide flight toward (destX, destY, destZ).
     * Returns true if airborne control handled this tick.
     */
    public boolean tickCruiseFlight(
            ChronicleBotEntity bot,
            int agentId,
            double destX, double destY, double destZ,
            int kingdomId,
            short currentGameDay,
            long serverTick,
            PostgresBatchFlusher dbFlusher
    ) {
        if (!hasUsableElytraEquipped(bot)) {
            return false;
        }

        double dx = destX - bot.getX();
        double dy = destY - bot.getY();
        double dz = destZ - bot.getZ();
        double horizDist = Math.sqrt(dx * dx + dz * dz);

        // Takeoff sequence if on ground
        if (!bot.isFallFlying()) {
            if (horizDist < 14.0) {
                return false; // Close enough to walk
            }
            if (bot.onGround()) {
                bot.applySimulatedInputs(1.0f, 0.0f, true, true, false);
                return true;
            }
            if (bot.getDeltaMovement().y < 0.0) {
                bot.startFallFlying();
                fireSafePropulsionRocket(bot, agentId, serverTick, 1);
                return true;
            }
            return true;
        }

        // Accumulate distance flown (for 500km NamedRelic ascension & flightSkill XP)
        Vec3 vel = bot.getDeltaMovement();
        double speedBlocksPerTick = vel.length();
        flightSoA.metersFlownTotal[agentId] += (float) speedBlocksPerTick;
        if (((serverTick + agentId) % 200L) == 0L && flightSoA.flightSkill[agentId] < 100) {
            flightSoA.flightSkill[agentId] = (byte) Math.min(100, flightSoA.flightSkill[agentId] + 1);
        }

        int skill = Byte.toUnsignedInt(flightSoA.flightSkill[agentId]);

        // Stall-Breaking Landing Flare within 10m of landing zone (never leave sneak stuck!)
        if (horizDist < 10.0 && Math.abs(dy) < 12.0) {
            applyPidAttitude(bot, agentId, desiredYawDeg(dx, dz), -55.0f, skill);
            if (bot.onGround() || speedBlocksPerTick < 0.18) {
                bot.stopFallFlying();
            }
            bot.applySimulatedInputs(0.0f, 0.0f, false, false, false);
            return true;
        }

        float targetYaw = desiredYawDeg(dx, dz);
        float targetPitch;

        // Phugoid Wave Gliding vs Altitude Gain
        if (dy > 16.0) {
            targetPitch = -28.0f; // Climb angle
            if (speedBlocksPerTick < 0.65 && (serverTick - flightSoA.lastRocketTick[agentId]) >= 45) {
                fireSafePropulsionRocket(bot, agentId, serverTick, 1);
            }
        } else {
            if (flightSoA.phugoidMode[agentId] == 0) {
                // Kinetic dive phase (+38 deg nose down in MC pitch coordinates where + is down)
                targetPitch = 36.0f;
                if (speedBlocksPerTick >= 1.48 || bot.getY() < destY + 12.0) {
                    flightSoA.phugoidMode[agentId] = 1;
                }
            } else {
                // Potential lift phase (-30 deg nose up in MC pitch coordinates where - is up)
                targetPitch = -30.0f;
                if (speedBlocksPerTick <= 0.68) {
                    flightSoA.phugoidMode[agentId] = 0;
                    if (bot.getY() < destY + 8.0 && (serverTick - flightSoA.lastRocketTick[agentId]) >= 60) {
                        fireSafePropulsionRocket(bot, agentId, serverTick, 1);
                    }
                }
            }
        }

        // 3-Ray Voxel Obstacle Avoidance Radar (novices < 20 skill scan closer and react slower!)
        double radarRange = skill < 20 ? 11.0 : 26.0;
        if (skill >= 20 || (serverTick % 4L == 0L)) {
            float avoidanceYawDelta = evaluateThreeRayObstacleRadar(bot, radarRange);
            if (Float.isNaN(avoidanceYawDelta)) {
                // All 3 rays blocked -> emergency pull-up climb!
                targetPitch = -48.0f;
                if ((serverTick - flightSoA.lastRocketTick[agentId]) >= 30) {
                    fireSafePropulsionRocket(bot, agentId, serverTick, 1);
                }
            } else {
                targetYaw += avoidanceYawDelta;
            }
        }

        applyPidAttitude(bot, agentId, targetYaw, targetPitch, skill);
        bot.applySimulatedInputs(0.0f, 0.0f, false, false, false);

        // Novice roof/spire collision chronicle check
        if (skill < 20 && bot.horizontalCollision && speedBlocksPerTick > 0.85 && dbFlusher != null) {
            dbFlusher.recordChronicleAsync(
                    kingdomId,
                    currentGameDay,
                    2,
                    "Новобранець повітряної гвардії " + bot.getGameProfile().getName() + " не впорався з крилами та врізався у дах вежі!",
                    bot.getBlockX(),
                    bot.getBlockZ()
            );
        }
        return true;
    }

    public void applyPidAttitude(ChronicleBotEntity bot, int agentId, float desiredYaw, float desiredPitch, int skill) {
        float yawErr = Mth.wrapDegrees(desiredYaw - bot.getYRot());
        float pitchErr = Mth.clamp(desiredPitch, -88.0f, 88.0f) - bot.getXRot();

        // Novice aerodynamic wobble when flightSkill < 20
        if (skill < 20) {
            float wobbleScale = (20 - skill) * 0.35f;
            ThreadLocalRandom rng = ThreadLocalRandom.current();
            yawErr += (float) (rng.nextGaussian() * wobbleScale);
            pitchErr += (float) (rng.nextGaussian() * wobbleScale * 0.7f);
        }

        float iYaw = Mth.clamp(flightSoA.yawIntegral[agentId] + yawErr, -35.0f, 35.0f);
        float dYaw = yawErr - flightSoA.prevYawError[agentId];
        flightSoA.yawIntegral[agentId] = iYaw;
        flightSoA.prevYawError[agentId] = yawErr;

        float iPitch = Mth.clamp(flightSoA.pitchIntegral[agentId] + pitchErr, -25.0f, 25.0f);
        float dPitch = pitchErr - flightSoA.prevPitchError[agentId];
        flightSoA.pitchIntegral[agentId] = iPitch;
        flightSoA.prevPitchError[agentId] = pitchErr;

        float deltaYaw = Mth.clamp(KP_YAW * yawErr + KI_YAW * iYaw + KD_YAW * dYaw, -20.0f, 20.0f);
        float deltaPitch = Mth.clamp(KP_PITCH * pitchErr + KI_PITCH * iPitch + KD_PITCH * dPitch, -15.0f, 15.0f);

        float newYaw = Mth.wrapDegrees(bot.getYRot() + deltaYaw);
        float newPitch = Mth.clamp(bot.getXRot() + deltaPitch, -88.0f, 88.0f);
        bot.setYRot(newYaw);
        bot.setYHeadRot(newYaw);
        bot.setXRot(newPitch);
    }

    /**
     * Spawns a strictly NON-EXPLOSIVE propulsion rocket (Fireworks(flightDuration, List.of()))
     * so airborne guards never suffer self-inflicted FireworkExplosion damage!
     */
    public boolean fireSafePropulsionRocket(ChronicleBotEntity bot, int agentId, long serverTick, int power) {
        var inv = bot.getInventory();
        int rocketSlot = -1;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).is(Items.FIREWORK_ROCKET)) {
                rocketSlot = i;
                break;
            }
        }
        if (rocketSlot != -1) {
            inv.getItem(rocketSlot).shrink(1);
        }

        ItemStack cleanRocket = new ItemStack(Items.FIREWORK_ROCKET, 1);
        cleanRocket.set(DataComponents.FIREWORKS, new Fireworks(Mth.clamp(power, 1, 3), List.of()));

        ServerLevel level = bot.serverLevel();
        FireworkRocketEntity rocketEntity = new FireworkRocketEntity(level, cleanRocket, bot);
        level.addFreshEntity(rocketEntity);
        flightSoA.lastRocketTick[agentId] = (int) serverTick;
        return true;
    }

    public static boolean hasUsableElytraEquipped(ChronicleBotEntity bot) {
        ItemStack chest = bot.getItemBySlot(EquipmentSlot.CHEST);
        return chest.is(Items.ELYTRA) && chest.getDamageValue() < chest.getMaxDamage() - 4;
    }

    private static float evaluateThreeRayObstacleRadar(ChronicleBotEntity bot, double range) {
        ServerLevel level = bot.serverLevel();
        Vec3 eye = bot.getEyePosition();
        Vec3 forward = bot.getLookAngle().scale(range);

        HitResult centerHit = level.clip(new ClipContext(eye, eye.add(forward), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
        if (centerHit.getType() == HitResult.Type.MISS) {
            return 0.0f;
        }

        Vec3 leftVec = forward.yRot((float) Math.toRadians(25.0));
        Vec3 rightVec = forward.yRot((float) Math.toRadians(-25.0));

        HitResult leftHit = level.clip(new ClipContext(eye, eye.add(leftVec), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
        HitResult rightHit = level.clip(new ClipContext(eye, eye.add(rightVec), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));

        boolean leftClear = leftHit.getType() == HitResult.Type.MISS;
        boolean rightClear = rightHit.getType() == HitResult.Type.MISS;

        if (leftClear && !rightClear) return -28.0f;
        if (rightClear && !leftClear) return 28.0f;
        if (leftClear) return -24.0f;
        return Float.NaN; // Boxed in laterally -> pull up vertically
    }

    public static float desiredYawDeg(double dx, double dz) {
        return (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
    }
}
