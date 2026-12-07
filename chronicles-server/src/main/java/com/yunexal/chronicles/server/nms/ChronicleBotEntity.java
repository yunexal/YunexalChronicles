package com.yunexal.chronicles.server.nms;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;

/**
 * Genuine NMS ServerPlayer representing a physically materialized LOD Tier-0 citizen.
 *
 * Strictly enforces simulated player inputs (zza, xxa, jumping, sprinting, shiftKeyDown)
 * passed into native travel(Vec3) physics. Teleport-based movement is strictly prohibited
 * and throws an IllegalStateException via SimPhaseGuard.
 */
public final class ChronicleBotEntity extends ServerPlayer {
    private final int agentId;
    private final LeakProofBotConnection botConnection;

    // Simulated control inputs updated each tick by Baritone A*, PID Elytra, or Mace Combat FSM
    private float inputForwardZza;
    private float inputStrafeXxa;
    private boolean inputJump;
    private boolean inputSprint;
    private boolean inputSneak;

    public ChronicleBotEntity(
            MinecraftServer server,
            ServerLevel level,
            GameProfile profile,
            int agentId
    ) {
        super(server, level, profile, ClientInformation.createDefault());
        this.agentId = agentId;
        this.botConnection = new LeakProofBotConnection();
        this.connection = new DiscardingBotPacketListener(server, this.botConnection, this);
        this.setInvulnerable(false);
    }

    public int getAgentId() {
        return agentId;
    }

    public LeakProofBotConnection getBotConnection() {
        return botConnection;
    }

    public void applySimulatedInputs(float forwardZza, float strafeXxa, boolean jump, boolean sprint, boolean sneak) {
        this.inputForwardZza = Math.max(-1.0f, Math.min(1.0f, forwardZza));
        this.inputStrafeXxa = Math.max(-1.0f, Math.min(1.0f, strafeXxa));
        this.inputJump = jump;
        this.inputSprint = sprint;
        this.inputSneak = sneak;
    }

    public void clearInputs() {
        this.inputForwardZza = 0.0f;
        this.inputStrafeXxa = 0.0f;
        this.inputJump = false;
        this.inputSprint = false;
        this.inputSneak = false;
    }

    /**
     * Updates biological scale (0.55 Child, 0.85 Apprentice, 1.00 Adult), max health, and movement speed
     * using vanilla 1.21.4 attributes—rendering seamlessly on stock clients with zero mods.
     */
    public void syncBiologicalAttributes(double scale, double maxHp, double baseMoveSpeed) {
        AttributeInstance scaleAttr = this.getAttribute(Attributes.SCALE);
        if (scaleAttr != null && Math.abs(scaleAttr.getBaseValue() - scale) > 0.005) {
            scaleAttr.setBaseValue(scale);
        }
        AttributeInstance hpAttr = this.getAttribute(Attributes.MAX_HEALTH);
        if (hpAttr != null && Math.abs(hpAttr.getBaseValue() - maxHp) > 0.05) {
            hpAttr.setBaseValue(maxHp);
            if (this.getHealth() > maxHp) {
                this.setHealth((float) maxHp);
            }
        }
        AttributeInstance speedAttr = this.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speedAttr != null && Math.abs(speedAttr.getBaseValue() - baseMoveSpeed) > 0.001) {
            speedAttr.setBaseValue(baseMoveSpeed);
        }
    }

    /**
     * Explicit per-tick orchestration invoked by Tier0EntityPoolManager.
     * Drives movement exclusively via zza/xxa/jumping/sprinting/shiftKeyDown -> super.tick()/doTick() -> travel(Vec3).
     */
    public void tickSimulatedCitizen() {
        SimPhaseGuard.enterLocomotionTick();
        try {
            this.xxa = this.inputStrafeXxa;
            this.zza = this.inputForwardZza;
            this.setJumping(this.inputJump);
            this.setSprinting(this.inputSprint);
            this.setShiftKeyDown(this.inputSneak);
            this.setYRot(net.minecraft.util.Mth.wrapDegrees(this.getYRot()));

            super.tick();
            super.doTick();
            this.botConnection.tick();
        } finally {
            SimPhaseGuard.exitLocomotionTick();
        }
    }

    @Override
    public void travel(Vec3 travelVector) {
        // Native Minecraft physics step: gravity, fluid buoyancy, ice friction, Elytra lift, knockback, collisions
        super.travel(travelVector);
    }

    @Override
    public void teleportTo(double x, double y, double z) {
        if (SimPhaseGuard.isInLocomotionTick()) {
            throw new UnsupportedOperationException("ChronicleBotEntity strictly prohibits teleport locomotion; use simulated inputs + travel(Vec3).");
        }
        super.teleportTo(x, y, z);
    }

    /**
     * Used ONLY during initial LOD Tier-2/1 -> Tier-0 materialization BEFORE entering world tick loop.
     */
    public void placeInitialMaterializedPosition(double x, double y, double z, float yaw, float pitch) {
        if (SimPhaseGuard.isInLocomotionTick()) {
            throw new IllegalStateException("Teleport locomotion via placeInitialMaterializedPosition is forbidden inside locomotion tick!");
        }
        super.moveTo(x, y, z, yaw, pitch);
        this.setYHeadRot(yaw);
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        return super.hurtServer(level, source, amount);
    }
}
