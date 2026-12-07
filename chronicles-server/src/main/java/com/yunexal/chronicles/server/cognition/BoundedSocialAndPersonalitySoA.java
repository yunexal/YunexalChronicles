package com.yunexal.chronicles.server.cognition;

import com.yunexal.chronicles.server.soa.AgentSoARegistry;

import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Contiguous 7-axis personality vectors and 128-slot Bounded Social Graph (2.56M primitive edges).
 */
public final class BoundedSocialAndPersonalitySoA {
    public static final int CAP = AgentSoARegistry.MAX_WORLD_BOTS;
    public static final int MAX_LINKS_PER_BOT = 128;
    public static final int TOTAL_EDGES = CAP * MAX_LINKS_PER_BOT; // 2,560,000

    public static final byte FLAG_SPOUSE = 1 << 0;
    public static final byte FLAG_KIN = 1 << 1;
    public static final byte FLAG_VENDETTA = 1 << 2;
    public static final byte FLAG_MENTOR = 1 << 3;

    // 7-axis normalized [0.0f .. 1.0f] traits
    public final float[] greed = new float[CAP];
    public final float[] bravery = new float[CAP];
    public final float[] diligence = new float[CAP];
    public final float[] gluttony = new float[CAP];
    public final float[] loyalty = new float[CAP];
    public final float[] ambition = new float[CAP];
    public final float[] gossipiness = new float[CAP];

    // Flattened 128-slot interpersonal graph per agent: index = (agentId << 7) + slot
    public final int[] targetAgentId = new int[TOTAL_EDGES];
    public final byte[] affinity = new byte[TOTAL_EDGES];        // -100 .. +100
    public final byte[] trust = new byte[TOTAL_EDGES];           // -100 .. +100
    public final byte[] relationFlags = new byte[TOTAL_EDGES];
    public final short[] lastInteractDay = new short[TOTAL_EDGES];

    // Also track human player UUID hash vendettas per bot (compact 4-slot array per bot)
    public final long[] humanVendettaUuidHash = new long[CAP * 4];

    public BoundedSocialAndPersonalitySoA() {
        Arrays.fill(targetAgentId, -1);
    }

    public void randomizeAdultTraits(int agentId, ThreadLocalRandom rng) {
        greed[agentId] = rng.nextFloat();
        bravery[agentId] = rng.nextFloat();
        diligence[agentId] = 0.25f + rng.nextFloat() * 0.75f;
        gluttony[agentId] = rng.nextFloat();
        loyalty[agentId] = 0.20f + rng.nextFloat() * 0.80f;
        ambition[agentId] = rng.nextFloat();
        gossipiness[agentId] = rng.nextFloat();
    }

    public void inheritTraitsWithMutation(int childId, int parentA, int parentB, ThreadLocalRandom rng) {
        greed[childId] = crossover(greed[parentA], greed[parentB], rng);
        bravery[childId] = crossover(bravery[parentA], bravery[parentB], rng);
        diligence[childId] = crossover(diligence[parentA], diligence[parentB], rng);
        gluttony[childId] = crossover(gluttony[parentA], gluttony[parentB], rng);
        loyalty[childId] = crossover(loyalty[parentA], loyalty[parentB], rng);
        ambition[childId] = crossover(ambition[parentA], ambition[parentB], rng);
        gossipiness[childId] = crossover(gossipiness[parentA], gossipiness[parentB], rng);
    }

    private static float crossover(float a, float b, ThreadLocalRandom rng) {
        float mut = (rng.nextFloat() * 0.30f) - 0.15f; // [-0.15 .. +0.15]
        return Math.clamp((a + b) * 0.5f + mut, 0.0f, 1.0f);
    }

    public void clearAgentLinks(int agentId) {
        int base = agentId << 7;
        Arrays.fill(targetAgentId, base, base + MAX_LINKS_PER_BOT, -1);
        Arrays.fill(affinity, base, base + MAX_LINKS_PER_BOT, (byte) 0);
        Arrays.fill(trust, base, base + MAX_LINKS_PER_BOT, (byte) 0);
        Arrays.fill(relationFlags, base, base + MAX_LINKS_PER_BOT, (byte) 0);
        Arrays.fill(humanVendettaUuidHash, agentId << 2, (agentId << 2) + 4, 0L);
    }

    public int findSlot(int observerId, int subjectId) {
        int base = observerId << 7;
        for (int s = 0; s < MAX_LINKS_PER_BOT; s++) {
            if (targetAgentId[base + s] == subjectId) {
                return base + s;
            }
        }
        return -1;
    }

    public int getDirectAffinity(int observerId, int subjectId, int diplomaticFallback) {
        int idx = findSlot(observerId, subjectId);
        return idx >= 0 ? affinity[idx] : diplomaticFallback;
    }

    public boolean hasVendettaAgainstAgent(int observerId, int subjectId) {
        int idx = findSlot(observerId, subjectId);
        return idx >= 0 && (relationFlags[idx] & FLAG_VENDETTA) != 0;
    }

    public void addHumanVendetta(int observerId, long humanUuidMixHash) {
        int base = observerId << 2;
        for (int i = 0; i < 4; i++) {
            if (humanVendettaUuidHash[base + i] == humanUuidMixHash || humanVendettaUuidHash[base + i] == 0L) {
                humanVendettaUuidHash[base + i] = humanUuidMixHash;
                return;
            }
        }
        humanVendettaUuidHash[base] = humanUuidMixHash;
    }

    public boolean hasHumanVendetta(int observerId, long humanUuidMixHash) {
        int base = observerId << 2;
        for (int i = 0; i < 4; i++) {
            if (humanVendettaUuidHash[base + i] == humanUuidMixHash && humanUuidMixHash != 0L) {
                return true;
            }
        }
        return false;
    }

    public void recordInteraction(int observerId, int subjectId, int deltaAffinity, int deltaTrust, byte addFlags, short currentDay) {
        if (observerId == subjectId || observerId < 0 || subjectId < 0) return;
        int existing = findSlot(observerId, subjectId);
        if (existing >= 0) {
            affinity[existing] = (byte) Math.clamp(affinity[existing] + deltaAffinity, -100, 100);
            trust[existing] = (byte) Math.clamp(trust[existing] + deltaTrust, -100, 100);
            relationFlags[existing] |= addFlags;
            lastInteractDay[existing] = currentDay;
            return;
        }

        int base = observerId << 7;
        int replaceIdx = -1;
        float lowestSalience = Float.MAX_VALUE;
        for (int s = 0; s < MAX_LINKS_PER_BOT; s++) {
            int idx = base + s;
            if (targetAgentId[idx] == -1) {
                replaceIdx = idx;
                break;
            }
            byte fl = relationFlags[idx];
            float salience = Math.abs(affinity[idx]) + 0.5f * Math.abs(trust[idx])
                    + (((fl & (FLAG_SPOUSE | FLAG_KIN)) != 0) ? 500.0f : 0.0f)
                    + (((fl & FLAG_VENDETTA) != 0) ? 400.0f : 0.0f)
                    - 1.5f * Math.max(0, currentDay - lastInteractDay[idx]);
            if (salience < lowestSalience) {
                lowestSalience = salience;
                replaceIdx = idx;
            }
        }

        if (replaceIdx >= 0) {
            targetAgentId[replaceIdx] = subjectId;
            affinity[replaceIdx] = (byte) Math.clamp(deltaAffinity, -100, 100);
            trust[replaceIdx] = (byte) Math.clamp(deltaTrust, -100, 100);
            relationFlags[replaceIdx] = addFlags;
            lastInteractDay[replaceIdx] = currentDay;
        }
    }

    public int findWorstEnemyInSlots(int observerId, int maxThresholdAffinity) {
        int base = observerId << 7;
        int worstTarget = -1;
        int worstAff = maxThresholdAffinity;
        for (int s = 0; s < MAX_LINKS_PER_BOT; s++) {
            int idx = base + s;
            int tid = targetAgentId[idx];
            if (tid >= 0 && affinity[idx] < worstAff) {
                worstAff = affinity[idx];
                worstTarget = tid;
            }
        }
        return worstTarget;
    }
}
