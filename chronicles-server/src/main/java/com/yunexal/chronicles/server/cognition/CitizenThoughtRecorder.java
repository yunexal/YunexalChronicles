package com.yunexal.chronicles.server.cognition;

import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import net.minecraft.core.BlockPos;

/**
 * Cache-friendly, zero-LLM live internal monologue & intent telemetry for materialized citizens,
 * enabling /vision thoughts & /dossier live mind-reading without mutating cognition isolation!
 */
public final class CitizenThoughtRecorder {
    public static final byte INTENT_IDLE = 0;
    public static final byte INTENT_ESCAPE_DIG = 1;
    public static final byte INTENT_CRAFT_STATION = 2;
    public static final byte INTENT_FORESTRY = 3;
    public static final byte INTENT_MINING = 4;
    public static final byte INTENT_FARMING = 5;
    public static final byte INTENT_BUILDING = 6;
    public static final byte INTENT_COMBAT = 7;
    public static final byte INTENT_SHELTER = 8;

    private final byte[] intentCategory = new byte[AgentSoARegistry.MAX_WORLD_BOTS];
    private final String[] currentGoalUk = new String[AgentSoARegistry.MAX_WORLD_BOTS];
    private final String[] currentThoughtUk = new String[AgentSoARegistry.MAX_WORLD_BOTS];
    private final int[] targetX = new int[AgentSoARegistry.MAX_WORLD_BOTS];
    private final int[] targetY = new int[AgentSoARegistry.MAX_WORLD_BOTS];
    private final int[] targetZ = new int[AgentSoARegistry.MAX_WORLD_BOTS];
    private final long[] lastUpdatedTick = new long[AgentSoARegistry.MAX_WORLD_BOTS];

    public void record(
            int agentId,
            byte intent,
            String goalUk,
            String thoughtUk,
            BlockPos dest,
            long tick
    ) {
        if (agentId < 0 || agentId >= AgentSoARegistry.MAX_WORLD_BOTS) return;
        intentCategory[agentId] = intent;
        currentGoalUk[agentId] = goalUk != null ? goalUk : "";
        currentThoughtUk[agentId] = thoughtUk != null ? thoughtUk : "";
        if (dest != null) {
            targetX[agentId] = dest.getX();
            targetY[agentId] = dest.getY();
            targetZ[agentId] = dest.getZ();
        }
        lastUpdatedTick[agentId] = tick;
    }

    public byte getIntent(int agentId) {
        return (agentId >= 0 && agentId < AgentSoARegistry.MAX_WORLD_BOTS) ? intentCategory[agentId] : INTENT_IDLE;
    }

    public String getGoalUk(int agentId) {
        String s = (agentId >= 0 && agentId < AgentSoARegistry.MAX_WORLD_BOTS) ? currentGoalUk[agentId] : null;
        return s != null && !s.isEmpty() ? s : "Оглядаюсь у поселенні";
    }

    public String getThoughtUk(int agentId) {
        String s = (agentId >= 0 && agentId < AgentSoARegistry.MAX_WORLD_BOTS) ? currentThoughtUk[agentId] : null;
        return s != null && !s.isEmpty() ? s : "Думаю, чим зайнятися далі...";
    }

    public BlockPos getTargetPos(int agentId) {
        if (agentId < 0 || agentId >= AgentSoARegistry.MAX_WORLD_BOTS) return BlockPos.ZERO;
        return new BlockPos(targetX[agentId], targetY[agentId], targetZ[agentId]);
    }

    public long getLastUpdatedTick(int agentId) {
        return (agentId >= 0 && agentId < AgentSoARegistry.MAX_WORLD_BOTS) ? lastUpdatedTick[agentId] : 0L;
    }
}
