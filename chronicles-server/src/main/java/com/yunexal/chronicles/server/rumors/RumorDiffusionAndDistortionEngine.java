package com.yunexal.chronicles.server.rumors;

import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.yunexal.chronicles.server.spatial.SpatialHashGrid2D;
import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Spatial Acoustic Rumor Diffusion & Deterministic "Telephone-Game" Distortion Engine (Phase 8.3 & 8.4):
 *
 *  - Conversations occur ONLY across physical proximity (<= 12.0 blocks in SpatialHashGrid2D),
 *  - Personality-driven distortion at each hop:
 *      1. Cowardly exaggeration (bravery < 0.20): multiplies troop/danger magnitude by 1.5x per hop!
 *      2. Greedy misdirection (greed > 0.80 on ORE_VEIN_DISCOVERY): shifts coordinates by 100-200m!
 *      3. Malicious framing (worst enemy affinity < -50): frames despised rival as blamedActorId!
 *      4. Natural coordinate drift (+-8m * hopCount) and credibility decay.
 */
public final class RumorDiffusionAndDistortionEngine {
    public static final double ACOUSTIC_GOSSIP_RADIUS = 12.0;

    private final GlobalRumorInternTable rumorTable;
    private final AgentKnowledgeSoA knowledgeSoA;
    private final BoundedSocialAndPersonalitySoA socialSoA;

    public RumorDiffusionAndDistortionEngine(
            GlobalRumorInternTable rumorTable,
            AgentKnowledgeSoA knowledgeSoA,
            BoundedSocialAndPersonalitySoA socialSoA
    ) {
        this.rumorTable = rumorTable;
        this.knowledgeSoA = knowledgeSoA;
        this.socialSoA = socialSoA;
    }

    /**
     * Deterministic Telephone-Game Distortion transform applied when speakerId retells sourceRumorId.
     */
    public int distortRumorOnRetell(int speakerId, int sourceRumorId, short currentGameDay, ThreadLocalRandom rng) {
        GlobalRumorInternTable.RumorTopic topic = rumorTable.getTopic(sourceRumorId);
        int mag = rumorTable.claimedMagnitude[sourceRumorId];
        int cx = rumorTable.claimedX[sourceRumorId];
        int cz = rumorTable.claimedZ[sourceRumorId];
        int blamed = rumorTable.blamedActorId[sourceRumorId];
        int nextHop = rumorTable.hopCount[sourceRumorId] + 1;
        boolean mutated = false;

        // 1. Cowardly Panic Inflation: bravery < 0.20 -> 1.5x enemy troop / threat count!
        if (socialSoA.bravery[speakerId] < 0.20f
                && (topic == GlobalRumorInternTable.RumorTopic.ARMY_MOBILIZATION
                || topic == GlobalRumorInternTable.RumorTopic.BANDIT_AMBUSH
                || topic == GlobalRumorInternTable.RumorTopic.PLAGUE_OUTBREAK)) {
            mag = Math.max(mag + 1, Math.round(mag * 1.5f));
            mutated = true;
        }

        // 2. Greedy Prospector Misdirection: greed > 0.80 -> shifts ore coordinates by 100..200m!
        if (socialSoA.greed[speakerId] > 0.80f && topic == GlobalRumorInternTable.RumorTopic.ORE_VEIN_DISCOVERY) {
            double angle = rng.nextDouble() * Math.PI * 2.0;
            double offsetDist = 100.0 + rng.nextDouble() * 100.0; // Strictly [100, 200] blocks away!
            cx += (int) Math.round(Math.cos(angle) * offsetDist);
            cz += (int) Math.round(Math.sin(angle) * offsetDist);
            mutated = true;
        } else if (socialSoA.gossipiness[speakerId] > 0.65f) {
            // Natural gossip coordinate drift
            int drift = 6 * nextHop;
            cx += rng.nextInt(-drift, drift + 1);
            cz += rng.nextInt(-drift, drift + 1);
            mutated = true;
        }

        // 3. Malicious Framing: if speaker has a despised enemy (affinity < -50), blame them!
        int hatedRival = socialSoA.findWorstEnemyInSlots(speakerId, -51);
        if (hatedRival != AgentSoARegistry.NULL_AGENT
                && (topic == GlobalRumorInternTable.RumorTopic.KING_ASSASSINATION
                || topic == GlobalRumorInternTable.RumorTopic.BANDIT_AMBUSH)) {
            blamed = hatedRival;
            mutated = true;
        }

        if (!mutated) {
            return sourceRumorId;
        }
        return rumorTable.forkMutatedRumor(sourceRumorId, blamed, cx, cz, mag, currentGameDay);
    }

    /**
     * Runs a sliced spatial gossip pass across active citizens within 12.0m acoustic range.
     */
    public int tickSlicedAcousticGossip(
            AgentSoARegistry soa,
            SpatialHashGrid2D.GridSnapshot grid,
            int sliceStartId,
            int sliceEndId,
            short currentGameDay
    ) {
        IntArrayList neighbors = new IntArrayList(16);
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        int transmissions = 0;

        for (int speaker = sliceStartId; speaker < sliceEndId; speaker++) {
            if (soa.aliveFlags[speaker] != AgentSoARegistry.ALIVE_ACTIVE || soa.inCombat[speaker]) {
                continue;
            }
            if (rng.nextFloat() > (0.12f + socialSoA.gossipiness[speaker] * 0.45f)) {
                continue;
            }
            int speakerBase = speaker * AgentKnowledgeSoA.SLOTS_PER_AGENT;
            int chosenSlot = rng.nextInt(AgentKnowledgeSoA.SLOTS_PER_AGENT);
            int rumorId = knowledgeSoA.knownRumorId[speakerBase + chosenSlot];
            if (rumorId == GlobalRumorInternTable.NULL_RUMOR) {
                continue;
            }

            grid.queryRadius(soa.dimensionId[speaker], soa.posX[speaker], soa.posZ[speaker], ACOUSTIC_GOSSIP_RADIUS, neighbors);
            if (neighbors.size() <= 1) {
                continue;
            }

            int retoldRumorId = distortRumorOnRetell(speaker, rumorId, currentGameDay, rng);
            int speakerCred = Byte.toUnsignedInt(knowledgeSoA.credibility[speakerBase + chosenSlot]);

            for (int i = 0; i < neighbors.size(); i++) {
                int listener = neighbors.getInt(i);
                if (listener == speaker || soa.inCombat[listener]) continue;
                if (knowledgeSoA.knowsRumorOrParent(rumorTable, listener, retoldRumorId)) continue;

                int trust = socialSoA.getDirectAffinity(listener, speaker, 15);
                int listenerCred = Math.max(10, Math.min(95, (speakerCred * (100 + trust)) / 210));
                knowledgeSoA.learnRumor(listener, retoldRumorId, listenerCred, currentGameDay);
                transmissions++;
            }
        }
        return transmissions;
    }
}
