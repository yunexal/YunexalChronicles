package com.yunexal.chronicles.server.rumors;

/**
 * Strictly Subjective Epistemic Gateway (Phase 8.1 - Enforced by ArchUnit!):
 *
 * AI decision packages (cognition, geopolitics) may NEVER inspect remote chunks,
 * foreign warehouses, or unencountered agents directly. They can ONLY query what a specific
 * citizen personally believes via AgentKnowledgeView!
 */
public final class AgentKnowledgeView {
    private final GlobalRumorInternTable rumorTable;
    private final AgentKnowledgeSoA knowledgeSoA;

    public record SubjectiveBelief(
            int rumorId,
            GlobalRumorInternTable.RumorTopic topic,
            int subjectId,
            int blamedActorId,
            int believedX,
            int believedZ,
            int believedMagnitude,
            int subjectiveCredibility,
            int hopCount
    ) {}

    public AgentKnowledgeView(GlobalRumorInternTable rumorTable, AgentKnowledgeSoA knowledgeSoA) {
        this.rumorTable = rumorTable;
        this.knowledgeSoA = knowledgeSoA;
    }

    public SubjectiveBelief findStrongestBeliefByTopic(
            int observerAgentId,
            GlobalRumorInternTable.RumorTopic desiredTopic,
            int minCredibility
    ) {
        int base = observerAgentId * AgentKnowledgeSoA.SLOTS_PER_AGENT;
        int bestSlot = -1;
        int bestCred = minCredibility - 1;

        for (int i = 0; i < AgentKnowledgeSoA.SLOTS_PER_AGENT; i++) {
            int idx = base + i;
            int rId = knowledgeSoA.knownRumorId[idx];
            if (rId == GlobalRumorInternTable.NULL_RUMOR) {
                continue;
            }
            if (rumorTable.getTopic(rId) == desiredTopic && knowledgeSoA.credibility[idx] > bestCred) {
                bestCred = knowledgeSoA.credibility[idx];
                bestSlot = idx;
            }
        }

        if (bestSlot == -1) {
            return null;
        }
        int rId = knowledgeSoA.knownRumorId[bestSlot];
        return new SubjectiveBelief(
                rId,
                desiredTopic,
                rumorTable.subjectId[rId],
                rumorTable.blamedActorId[rId],
                rumorTable.claimedX[rId],
                rumorTable.claimedZ[rId],
                rumorTable.claimedMagnitude[rId],
                bestCred,
                Byte.toUnsignedInt(rumorTable.hopCount[rId])
        );
    }
}
