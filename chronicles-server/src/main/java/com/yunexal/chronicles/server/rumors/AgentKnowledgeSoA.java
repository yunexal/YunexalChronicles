package com.yunexal.chronicles.server.rumors;

import com.yunexal.chronicles.server.soa.AgentSoARegistry;

import java.util.Arrays;

/**
 * Bounded 24-slot per-citizen epistemic belief memory (Phase 8.2):
 * 20,000 * 24 = 480,000 primitive slots (~3.3 MB total RAM).
 * Citizens ONLY act on beliefs stored inside their own 24 slots—zero global omniscience!
 */
public final class AgentKnowledgeSoA {
    public static final int CAP = AgentSoARegistry.MAX_WORLD_BOTS;
    public static final int SLOTS_PER_AGENT = 24;
    public static final int TOTAL_SLOTS = CAP * SLOTS_PER_AGENT;

    public final int[] knownRumorId = new int[TOTAL_SLOTS];
    public final byte[] credibility = new byte[TOTAL_SLOTS]; // 0..100 subjective confidence
    public final short[] heardDay = new short[TOTAL_SLOTS];

    public AgentKnowledgeSoA() {
        Arrays.fill(knownRumorId, GlobalRumorInternTable.NULL_RUMOR);
    }

    public void clearKnowledge(int agentId) {
        int base = agentId * SLOTS_PER_AGENT;
        Arrays.fill(knownRumorId, base, base + SLOTS_PER_AGENT, GlobalRumorInternTable.NULL_RUMOR);
        Arrays.fill(credibility, base, base + SLOTS_PER_AGENT, (byte) 0);
    }

    public boolean knowsRumorOrParent(GlobalRumorInternTable table, int agentId, int rumorId) {
        int base = agentId * SLOTS_PER_AGENT;
        int rootParent = table.parentRumorId[rumorId] != GlobalRumorInternTable.NULL_RUMOR
                ? table.parentRumorId[rumorId]
                : rumorId;
        for (int i = 0; i < SLOTS_PER_AGENT; i++) {
            int r = knownRumorId[base + i];
            if (r == rumorId || r == rootParent) {
                return true;
            }
        }
        return false;
    }

    public void learnRumor(int agentId, int rumorId, int credScore, short currentDay) {
        int base = agentId * SLOTS_PER_AGENT;
        int replaceIdx = -1;
        int lowestRank = Integer.MAX_VALUE;

        for (int i = 0; i < SLOTS_PER_AGENT; i++) {
            int idx = base + i;
            if (knownRumorId[idx] == rumorId) {
                credibility[idx] = (byte) Math.max(credibility[idx], Math.min(100, credScore));
                heardDay[idx] = currentDay;
                return;
            }
            if (knownRumorId[idx] == GlobalRumorInternTable.NULL_RUMOR) {
                replaceIdx = idx;
                break;
            }
            int agePenalty = Math.max(0, currentDay - heardDay[idx]) * 4;
            int rank = Byte.toUnsignedInt(credibility[idx]) - agePenalty;
            if (rank < lowestRank) {
                lowestRank = rank;
                replaceIdx = idx;
            }
        }

        if (replaceIdx != -1) {
            knownRumorId[replaceIdx] = rumorId;
            credibility[replaceIdx] = (byte) Math.max(1, Math.min(100, credScore));
            heardDay[replaceIdx] = currentDay;
        }
    }
}
