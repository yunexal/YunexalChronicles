package com.yunexal.chronicles.server.rumors;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Global Ring-Buffered Rumor Intern Table (MAX_ACTIVE_RUMORS = 65_536) for Phase 8.
 * Stores all objective origins AND mutated "Telephone-Game" forks in compact primitive arrays
 * so 20,000 citizens reference rumors by 32-bit rumorId with zero per-bot object duplication.
 */
public final class GlobalRumorInternTable {
    public static final int MAX_ACTIVE_RUMORS = 65_536;
    public static final int MASK = MAX_ACTIVE_RUMORS - 1;
    public static final int NULL_RUMOR = -1;

    public enum RumorTopic {
        NONE,
        ORE_VEIN_DISCOVERY,
        ARMY_MOBILIZATION,
        KING_ASSASSINATION,
        TRADE_SURPLUS,
        NAMED_RELIC_SIGHTING,
        BANDIT_AMBUSH,
        PLAGUE_OUTBREAK
    }

    public final byte[] topicOrdinal = new byte[MAX_ACTIVE_RUMORS];
    public final int[] subjectId = new int[MAX_ACTIVE_RUMORS];       // AgentId, KingdomId, or RelicId
    public final int[] blamedActorId = new int[MAX_ACTIVE_RUMORS];   // Who is claimed responsible (distortable!)
    public final int[] claimedX = new int[MAX_ACTIVE_RUMORS];
    public final int[] claimedZ = new int[MAX_ACTIVE_RUMORS];
    public final int[] claimedMagnitude = new int[MAX_ACTIVE_RUMORS]; // Troop size, ore richness, bounty
    public final byte[] hopCount = new byte[MAX_ACTIVE_RUMORS];
    public final short[] originGameDay = new short[MAX_ACTIVE_RUMORS];
    public final int[] parentRumorId = new int[MAX_ACTIVE_RUMORS];

    private final AtomicInteger sequence = new AtomicInteger(1);

    public int mintObjectiveRumor(
            RumorTopic topic,
            int subject,
            int actor,
            int x,
            int z,
            int magnitude,
            short gameDay
    ) {
        int slot = sequence.getAndIncrement() & MASK;
        topicOrdinal[slot] = (byte) topic.ordinal();
        subjectId[slot] = subject;
        blamedActorId[slot] = actor;
        claimedX[slot] = x;
        claimedZ[slot] = z;
        claimedMagnitude[slot] = magnitude;
        hopCount[slot] = 0;
        originGameDay[slot] = gameDay;
        parentRumorId[slot] = NULL_RUMOR;
        return slot;
    }

    public int forkMutatedRumor(
            int parentSlot,
            int newBlamedActor,
            int newClaimedX,
            int newClaimedZ,
            int newMagnitude,
            short gameDay
    ) {
        int slot = sequence.getAndIncrement() & MASK;
        topicOrdinal[slot] = topicOrdinal[parentSlot];
        subjectId[slot] = subjectId[parentSlot];
        blamedActorId[slot] = newBlamedActor;
        claimedX[slot] = newClaimedX;
        claimedZ[slot] = newClaimedZ;
        claimedMagnitude[slot] = Math.max(1, newMagnitude);
        hopCount[slot] = (byte) Math.min(120, hopCount[parentSlot] + 1);
        originGameDay[slot] = gameDay;
        parentRumorId[slot] = parentSlot;
        return slot;
    }

    public RumorTopic getTopic(int rumorId) {
        if (rumorId < 0 || rumorId >= MAX_ACTIVE_RUMORS) {
            return RumorTopic.NONE;
        }
        RumorTopic[] vals = RumorTopic.values();
        int ord = Byte.toUnsignedInt(topicOrdinal[rumorId]);
        return ord < vals.length ? vals[ord] : RumorTopic.NONE;
    }
}
