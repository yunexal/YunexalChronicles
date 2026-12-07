package com.yunexal.chronicles.server.cognition;

import com.yunexal.chronicles.server.soa.AgentSoARegistry;

import java.util.Arrays;

/**
 * Deterministic Hysteresis Utility AI + Zero-Allocation 64-Bit Bitmask GOAP Planner.
 */
public final class UtilityAiAndGoapEngine {
    public static final float HYSTERESIS_BONUS = 0.18f;
    public static final int MIN_COMMIT_TICKS = 60;
    public static final int MAX_COMMIT_TICKS = 600;

    // 64-bit World-State Bitmask flags for GOAP
    public static final long WS_HAS_LOGS            = 1L << 0;
    public static final long WS_HAS_PLANKS          = 1L << 1;
    public static final long WS_HAS_STICKS          = 1L << 2;
    public static final long WS_HAS_COBBLESTONE     = 1L << 3;
    public static final long WS_HAS_RAW_IRON        = 1L << 4;
    public static final long WS_HAS_COAL_FUEL       = 1L << 5;
    public static final long WS_HAS_IRON_INGOTS     = 1L << 6;
    public static final long WS_HAS_PICKAXE         = 1L << 7;
    public static final long WS_HAS_AXE             = 1L << 8;
    public static final long WS_HAS_WEAPON          = 1L << 9;
    public static final long WS_HAS_FOOD_RATION     = 1L << 10;
    public static final long WS_WAREHOUSE_HAS_IRON  = 1L << 11;
    public static final long WS_WAREHOUSE_HAS_WOOD  = 1L << 12;
    public static final long WS_WAREHOUSE_HAS_FOOD  = 1L << 13;
    public static final long WS_JOB_QUOTA_MET       = 1L << 14;
    public static final long WS_HEAVY_CORE_BREEZE   = 1L << 15;
    public static final long WS_HAS_MACE            = 1L << 16;

    public enum GoalId {
        IDLE_PATROL,
        SURVIVE_FLEE,
        EAT_MEAL,
        SLEEP_REST,
        FULFILL_PROFESSION,
        EQUIP_CRAFT_GEAR,
        SOCIALIZE_TAVERN,
        HUNT_VENDETTA,
        PURSUE_NAMED_RELIC,
        DEFEND_OR_WAGE_WAR,
        DELIVER_COURIER_DISPATCH
    }

    public record GoapAction(
            byte id,
            String name,
            long preconditions,
            long effects,
            float baseCost
    ) {}

    public static final GoapAction[] DEFAULT_CATALOG = {
            new GoapAction((byte) 1, "ChopNaturalTree", 0L, WS_HAS_LOGS, 5.0f),
            new GoapAction((byte) 2, "WithdrawWarehouseWood", WS_WAREHOUSE_HAS_WOOD, WS_HAS_LOGS, 1.8f),
            new GoapAction((byte) 3, "CraftOakPlanks", WS_HAS_LOGS, WS_HAS_PLANKS, 1.0f),
            new GoapAction((byte) 4, "CraftSticks", WS_HAS_PLANKS, WS_HAS_STICKS, 1.0f),
            new GoapAction((byte) 5, "QuarryCobblestone", WS_HAS_PICKAXE, WS_HAS_COBBLESTONE, 4.0f),
            new GoapAction((byte) 6, "CraftWoodenPickaxe", WS_HAS_PLANKS | WS_HAS_STICKS, WS_HAS_PICKAXE, 2.2f),
            new GoapAction((byte) 7, "MineIronAndCoal", WS_HAS_PICKAXE, WS_HAS_RAW_IRON | WS_HAS_COAL_FUEL, 7.5f),
            new GoapAction((byte) 8, "WithdrawWarehouseIron", WS_WAREHOUSE_HAS_IRON, WS_HAS_IRON_INGOTS, 2.0f),
            new GoapAction((byte) 9, "SmeltIronIngots", WS_HAS_RAW_IRON | WS_HAS_COAL_FUEL, WS_HAS_IRON_INGOTS, 4.5f),
            new GoapAction((byte) 10, "SmithIronPickaxe", WS_HAS_IRON_INGOTS | WS_HAS_STICKS, WS_HAS_PICKAXE, 2.0f),
            new GoapAction((byte) 11, "SmithIronSword", WS_HAS_IRON_INGOTS | WS_HAS_STICKS, WS_HAS_WEAPON, 2.5f),
            new GoapAction((byte) 12, "ForgeHeavyMace", WS_HEAVY_CORE_BREEZE | WS_HAS_IRON_INGOTS, WS_HAS_MACE | WS_HAS_WEAPON, 3.0f),
            new GoapAction((byte) 13, "WithdrawWarehouseFood", WS_WAREHOUSE_HAS_FOOD, WS_HAS_FOOD_RATION, 1.5f),
            new GoapAction((byte) 14, "HarvestFarmWheatBread", 0L, WS_HAS_FOOD_RATION | WS_JOB_QUOTA_MET, 4.8f),
            new GoapAction((byte) 15, "ExecuteProfessionShift", WS_HAS_PICKAXE, WS_JOB_QUOTA_MET, 3.5f)
    };

    // Per-agent active goal & plan state (SoA)
    public final byte[] activeGoalOrdinal = new byte[AgentSoARegistry.MAX_WORLD_BOTS];
    public final long[] goalCommittedAtTick = new long[AgentSoARegistry.MAX_WORLD_BOTS];
    public final byte[] currentPlanStep = new byte[AgentSoARegistry.MAX_WORLD_BOTS];
    public final byte[] planLength = new byte[AgentSoARegistry.MAX_WORLD_BOTS];
    public final byte[] flattenedPlans = new byte[AgentSoARegistry.MAX_WORLD_BOTS * 8];

    private static final class ScratchArena {
        final long[] states = new long[64];
        final float[] gCost = new float[64];
        final float[] fCost = new float[64];
        final int[] parentIdx = new int[64];
        final byte[] actionId = new byte[64];
        final boolean[] closed = new boolean[64];
    }

    private static final ThreadLocal<ScratchArena> SCRATCH = ThreadLocal.withInitial(ScratchArena::new);

    public GoalId evaluateBestGoal(
            int agentId,
            long currentTick,
            boolean isNight,
            boolean settlementUnderAttack,
            boolean hasCourierAssignment,
            boolean knowsRelicRumor,
            boolean hasActiveVendetta,
            AgentSoARegistry soa,
            BoundedSocialAndPersonalitySoA psych
    ) {
        GoalId current = GoalId.values()[activeGoalOrdinal[agentId]];
        long ticksHeld = currentTick - goalCommittedAtTick[agentId];

        float hpFrac = Math.clamp(soa.health[agentId] / Math.max(1.0f, soa.maxHealth[agentId]), 0.0f, 1.0f);
        float surviveScore = (hpFrac < 0.30f) ? (1.0f - hpFrac) * (1.15f - 0.5f * psych.bravery[agentId]) : 0.0f;
        if (surviveScore > 0.85f) {
            commitGoal(agentId, GoalId.SURVIVE_FLEE, current, currentTick);
            return GoalId.SURVIVE_FLEE;
        }

        if (ticksHeld < MIN_COMMIT_TICKS && current != GoalId.IDLE_PATROL && !settlementUnderAttack) {
            return current;
        }

        if (hasCourierAssignment) {
            commitGoal(agentId, GoalId.DELIVER_COURIER_DISPATCH, current, currentTick);
            return GoalId.DELIVER_COURIER_DISPATCH;
        }

        float hungerDeficit = Math.clamp((20.0f - soa.hunger[agentId]) / 16.0f, 0.0f, 1.0f);
        float eatScore = (float) Math.pow(hungerDeficit, 2.2 - 0.8 * psych.gluttony[agentId]);

        float sleepScore = isNight ? (0.55f + 0.25f * (1.0f - psych.diligence[agentId])) : 0.05f;
        float workScore = (!isNight ? 1.0f : 0.30f) * (0.35f + 0.60f * psych.diligence[agentId]) * (1.0f - 0.5f * eatScore);
        float tavernScore = (isNight ? 0.65f : 0.22f) * (0.4f * psych.gossipiness[agentId] + 0.4f * psych.gluttony[agentId]);
        float defendScore = settlementUnderAttack ? (0.50f + 0.50f * psych.bravery[agentId] * (0.5f + 0.5f * psych.loyalty[agentId])) : 0.0f;
        float vendettaScore = hasActiveVendetta ? (0.45f + 0.45f * psych.bravery[agentId]) : 0.0f;
        float relicScore = knowsRelicRumor ? (0.35f * psych.ambition[agentId] + 0.45f * psych.greed[agentId]) : 0.0f;

        GoalId best = GoalId.IDLE_PATROL;
        float bestScore = 0.15f;

        GoalId[] candidates = {
                GoalId.SURVIVE_FLEE, GoalId.DEFEND_OR_WAGE_WAR, GoalId.EAT_MEAL,
                GoalId.FULFILL_PROFESSION, GoalId.SLEEP_REST, GoalId.SOCIALIZE_TAVERN,
                GoalId.HUNT_VENDETTA, GoalId.PURSUE_NAMED_RELIC
        };
        float[] rawScores = {
                surviveScore, defendScore, eatScore,
                workScore, sleepScore, tavernScore,
                vendettaScore, relicScore
        };

        for (int i = 0; i < candidates.length; i++) {
            float sc = rawScores[i];
            if (candidates[i] == current && ticksHeld < MAX_COMMIT_TICKS) {
                sc += HYSTERESIS_BONUS;
            }
            if (sc > bestScore) {
                bestScore = sc;
                best = candidates[i];
            }
        }

        commitGoal(agentId, best, current, currentTick);
        return best;
    }

    private void commitGoal(int agentId, GoalId next, GoalId prev, long tick) {
        if (next != prev) {
            activeGoalOrdinal[agentId] = (byte) next.ordinal();
            goalCommittedAtTick[agentId] = tick;
            currentPlanStep[agentId] = 0;
            planLength[agentId] = 0;
        }
    }

    /**
     * Zero-allocation forward bitmask A* planner over up to 64 search states (max depth 8).
     */
    public int planActions(long startMask, long goalMask, GoapAction[] catalog, byte[] outActionIds) {
        if ((startMask & goalMask) == goalMask) {
            return 0;
        }
        ScratchArena arena = SCRATCH.get();
        Arrays.fill(arena.closed, false);
        int nodeCount = 1;
        arena.states[0] = startMask;
        arena.gCost[0] = 0f;
        arena.fCost[0] = Long.bitCount(goalMask & ~startMask);
        arena.parentIdx[0] = -1;
        arena.actionId[0] = 0;

        while (true) {
            int cur = -1;
            float bestF = Float.MAX_VALUE;
            for (int i = 0; i < nodeCount; i++) {
                if (!arena.closed[i] && arena.fCost[i] < bestF) {
                    bestF = arena.fCost[i];
                    cur = i;
                }
            }
            if (cur < 0) {
                return 0; // Unsolvable under current preconditions
            }
            long curState = arena.states[cur];
            if ((curState & goalMask) == goalMask) {
                int len = 0;
                int trace = cur;
                byte[] rev = new byte[8];
                while (trace > 0 && len < 8) {
                    rev[len++] = arena.actionId[trace];
                    trace = arena.parentIdx[trace];
                }
                for (int i = 0; i < len; i++) {
                    outActionIds[i] = rev[len - 1 - i];
                }
                return len;
            }

            arena.closed[cur] = true;
            for (GoapAction act : catalog) {
                if ((curState & act.preconditions()) != act.preconditions()) {
                    continue;
                }
                long nextState = curState | act.effects();
                if (nextState == curState) continue;

                float tentativeG = arena.gCost[cur] + act.baseCost();
                int existing = -1;
                for (int i = 0; i < nodeCount; i++) {
                    if (arena.states[i] == nextState) {
                        existing = i;
                        break;
                    }
                }
                float h = Long.bitCount(goalMask & ~nextState);
                if (existing >= 0) {
                    if (tentativeG < arena.gCost[existing]) {
                        arena.gCost[existing] = tentativeG;
                        arena.fCost[existing] = tentativeG + h;
                        arena.parentIdx[existing] = cur;
                        arena.actionId[existing] = act.id();
                        arena.closed[existing] = false;
                    }
                } else if (nodeCount < 64) {
                    int idx = nodeCount++;
                    arena.states[idx] = nextState;
                    arena.gCost[idx] = tentativeG;
                    arena.fCost[idx] = tentativeG + h;
                    arena.parentIdx[idx] = cur;
                    arena.actionId[idx] = act.id();
                }
            }
        }
    }
}
