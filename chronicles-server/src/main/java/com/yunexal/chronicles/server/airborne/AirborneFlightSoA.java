package com.yunexal.chronicles.server.airborne;

import com.yunexal.chronicles.server.soa.AgentSoARegistry;

import java.nio.ByteBuffer;

/**
 * Contiguous SoA state for Airborne Guard Division pilots (Phase 4):
 * PID controller integrals, phugoid glide phase, rocket cooldowns, flightSkill (0..100),
 * cumulative meters flown (for 500km NamedRelic ascension), and the 5-Phase Orbital Mace FSM.
 */
public final class AirborneFlightSoA {
    public static final int CAP = AgentSoARegistry.MAX_WORLD_BOTS;

    // 5-Phase Orbital Mace Dive-Bombing FSM states
    public static final byte MACE_IDLE = 0;
    public static final byte MACE_PHASE1_ORBITAL_CLIMB = 1;
    public static final byte MACE_PHASE2_LEAD_INTERCEPT = 2;
    public static final byte MACE_PHASE3_STEEP_DIVE = 3;
    public static final byte MACE_PHASE4_ARMOR_SWAP_STRIKE = 4;
    public static final byte MACE_PHASE5_WIND_BURST_OR_POGO = 5;

    // PID state
    public final float[] yawIntegral = new float[CAP];
    public final float[] prevYawError = new float[CAP];
    public final float[] pitchIntegral = new float[CAP];
    public final float[] prevPitchError = new float[CAP];

    // Flight progression & rocket throttling
    public final byte[] flightSkill = new byte[CAP]; // 0..100 (< 20 = novice crash risk)
    public final byte[] phugoidMode = new byte[CAP]; // 0 = diving for speed, 1 = pulling up for lift
    public final int[] lastRocketTick = new int[CAP];
    public final float[] metersFlownTotal = new float[CAP];

    // Mace FSM state
    public final byte[] macePhase = new byte[CAP];
    public final byte[] windBurstChainCount = new byte[CAP];
    public final int[] lastWindChargeTick = new int[CAP];
    public final int[] savedElytraSlot = new int[CAP]; // Inventory slot holding swapped Elytra during dive strike
    public final double[] lastTargetAnchorX = new double[CAP];
    public final double[] lastTargetAnchorZ = new double[CAP];

    public AirborneFlightSoA() {
        java.util.Arrays.fill(savedElytraSlot, -1);
    }

    public byte[] serializeAgentAirborneState(int id) {
        ByteBuffer buf = ByteBuffer.allocate(24);
        buf.put(flightSkill[id]);
        buf.put(phugoidMode[id]);
        buf.put(macePhase[id]);
        buf.put(windBurstChainCount[id]);
        buf.putFloat(metersFlownTotal[id]);
        buf.putInt(savedElytraSlot[id]);
        buf.putFloat(yawIntegral[id]);
        buf.putFloat(pitchIntegral[id]);
        return buf.array();
    }

    public void deserializeAgentAirborneState(int id, byte[] blob) {
        if (blob == null || blob.length < 24) {
            return;
        }
        ByteBuffer buf = ByteBuffer.wrap(blob);
        flightSkill[id] = buf.get();
        phugoidMode[id] = buf.get();
        macePhase[id] = buf.get();
        windBurstChainCount[id] = buf.get();
        metersFlownTotal[id] = buf.getFloat();
        savedElytraSlot[id] = buf.getInt();
        yawIntegral[id] = buf.getFloat();
        pitchIntegral[id] = buf.getFloat();
    }
}
