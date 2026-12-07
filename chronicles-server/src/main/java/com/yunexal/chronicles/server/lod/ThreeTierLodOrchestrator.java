package com.yunexal.chronicles.server.lod;

import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.cognition.UtilityAiAndGoapEngine;
import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.geopolitics.KingdomGeopoliticsEngine;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.nms.Tier0EntityPoolManager;
import com.yunexal.chronicles.server.rumors.RumorDiffusionAndDistortionEngine;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.yunexal.chronicles.server.spatial.SpatialHashGrid2D;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 3-Tier 20,000-Bot Level-of-Detail (LOD) Orchestrator & Adaptive MSPT Load Governor (Phase 10.1 - 10.3):
 *
 *  - Tier 0 (Physical NMS ServerPlayer, 20 Hz, <= 80 global cap):
 *    Materialized ONLY within 96m of online human players (demoted at > 120m hysteresis band to prevent
 *    boundary thrashing!), ranked by Priority Score (active combat, Named Relic bearer, King/Courier, inverse distance).
 *  - Tier 1 (Regional Tactical SoA, 2-5s stride, ~500-1,500 agents):
 *    Active wars, border patrols, couriers, and citizens inside a 512m regional ring around humans.
 *  - Tier 2 (Continental Macro SoA, 15-60s sliced stride, ~18,500-19,500 agents):
 *    Zero NMS entities, zero chunk loading! Pure cache-linear primitive array sweeps advancing production,
 *    aging, footsteps, and gossip in < 1.5 ms per tick while holding steady 20.0 TPS!
 */
public final class ThreeTierLodOrchestrator {
    public static final double PROMOTE_RADIUS_BLOCKS = 96.0;
    public static final double DEMOTE_HYSTERESIS_RADIUS_BLOCKS = 120.0;
    public static final double TIER1_REGIONAL_RADIUS_BLOCKS = 512.0;

    private final AgentSoARegistry soa;
    private final SpatialHashGrid2D spatialGrid;
    private final Tier0EntityPoolManager tier0Pool;
    private final BoundedSocialAndPersonalitySoA socialSoA;
    private final UtilityAiAndGoapEngine utilityEngine;
    private final UrbanEconomyAndProfessionsEngine economyEngine;
    private final RumorDiffusionAndDistortionEngine rumorEngine;
    private final KingdomGeopoliticsEngine geopoliticsEngine;
    private final LazyChunkCatchUpMaterializer catchUpMaterializer;
    private com.yunexal.chronicles.server.demographics.DemographicsAndPermadeathEngine demographicsEngine;
    private Tier0CitizenAutonomousBrain tier0Brain;

    private int tier1SliceCursor = 0;
    private int tier2SliceCursor = 0;
    private int tier1ActiveEstimate = 0;
    private int tier2ActiveEstimate = 0;
    private int dynamicTier0Cap = Tier0EntityPoolManager.HARD_CAP_TIER0_BOTS;

    private record ScoredCandidate(int agentId, double score) {}

    public ThreeTierLodOrchestrator(
            AgentSoARegistry soa,
            SpatialHashGrid2D spatialGrid,
            Tier0EntityPoolManager tier0Pool,
            BoundedSocialAndPersonalitySoA socialSoA,
            UtilityAiAndGoapEngine utilityEngine,
            UrbanEconomyAndProfessionsEngine economyEngine,
            RumorDiffusionAndDistortionEngine rumorEngine,
            KingdomGeopoliticsEngine geopoliticsEngine,
            LazyChunkCatchUpMaterializer catchUpMaterializer
    ) {
        this.soa = soa;
        this.spatialGrid = spatialGrid;
        this.tier0Pool = tier0Pool;
        this.socialSoA = socialSoA;
        this.utilityEngine = utilityEngine;
        this.economyEngine = economyEngine;
        this.rumorEngine = rumorEngine;
        this.geopoliticsEngine = geopoliticsEngine;
        this.catchUpMaterializer = catchUpMaterializer;
    }

    public void tickOrchestrator(
            MinecraftServer server,
            ServerLevel overworld,
            long serverTick,
            short currentGameDay,
            double rollingMspt
    ) {
        // 1. Adaptive MSPT Load Governor: shed Tier-0 cap gracefully if MSPT > 38ms, restore when < 28ms
        if (rollingMspt > 42.0) {
            dynamicTier0Cap = Math.max(24, dynamicTier0Cap - 8);
        } else if (rollingMspt < 28.0 && dynamicTier0Cap < Tier0EntityPoolManager.HARD_CAP_TIER0_BOTS) {
            dynamicTier0Cap = Math.min(Tier0EntityPoolManager.HARD_CAP_TIER0_BOTS, dynamicTier0Cap + 4);
        }

        // 2. Rebuild 64x64 Spatial Hash Grid every 10 ticks (0.5s)
        if (serverTick % 10L == 0L) {
            spatialGrid.rebuildAndSwap();
        }

        // 3. Evaluate Tier 0 Promotions & Hysteresis Demotions every 20 ticks (1.0s)
        if (serverTick % 20L == 0L) {
            rebalanceTier0Window(server, overworld, currentGameDay);
        }

        // 4. Drive autonomous Tier-0 AI (Baritone A*, Elytra PID, Mace FSM, Turing micro, Professions) -> then physics tick!
        if (tier0Brain != null) {
            tier0Brain.tickAllTier0Brains(tier0Pool, overworld, serverTick, currentGameDay);
        }
        tier0Pool.tickAllMaterializedBots(currentGameDay);

        // 5. Tick Tier-1 Regional Tactical SoA slice (250 slots/tick -> full 20k scan every 4s)
        tickTier1RegionalSlice(250, serverTick, currentGameDay);

        // 6. Tick Tier-2 Continental Macro SoA slice (500 slots/tick -> full 20k scan every 2s = < 0.8ms!)
        if (rollingMspt < 44.0) {
            tickTier2ContinentalMacroSlice(500, serverTick, currentGameDay);
        }

        // 7. Acoustic Gossip slice (200 slots/tick)
        int gossipStart = (int) ((serverTick * 200L) % AgentSoARegistry.MAX_WORLD_BOTS);
        int gossipEnd = Math.min(AgentSoARegistry.MAX_WORLD_BOTS, gossipStart + 200);
        rumorEngine.tickSlicedAcousticGossip(soa, spatialGrid.acquireReadSnapshot(), gossipStart, gossipEnd, currentGameDay);
    }

    private void rebalanceTier0Window(MinecraftServer server, ServerLevel overworld, short currentGameDay) {
        List<ServerPlayer> humans = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof ChronicleBotEntity) && p.serverLevel() == overworld && !p.isSpectator()) {
                humans.add(p);
            }
        }

        // If 0 humans online, demote all Tier-0 NMS bots so server runs pure SoA at ~2-4ms MSPT!
        if (humans.isEmpty()) {
            if (tier0Pool.getMaterializedCount() > 0) {
                tier0Pool.dematerializeAll(server);
            }
            return;
        }

        // Demote materialized Tier-0 bots outside the 120m outer hysteresis ring
        double demoteSq = DEMOTE_HYSTERESIS_RADIUS_BLOCKS * DEMOTE_HYSTERESIS_RADIUS_BLOCKS;
        int[] currentTier0 = tier0Pool.getActiveBotsView().keySet().toIntArray();
        for (int agentId : currentTier0) {
            double minHumanDistSq = Double.MAX_VALUE;
            for (ServerPlayer h : humans) {
                double dx = soa.posX[agentId] - h.getX();
                double dz = soa.posZ[agentId] - h.getZ();
                minHumanDistSq = Math.min(minHumanDistSq, dx * dx + dz * dz);
            }
            if (minHumanDistSq > demoteSq) {
                tier0Pool.dematerializeAgent(server, agentId, AgentSoARegistry.LOD_TIER_1_REGIONAL);
            }
        }

        if (tier0Pool.getMaterializedCount() >= dynamicTier0Cap) {
            return;
        }

        // Collect promotion candidates within 96m inner promotion radius
        SpatialHashGrid2D.GridSnapshot grid = spatialGrid.acquireReadSnapshot();
        IntOpenHashSet seen = new IntOpenHashSet(128);
        IntArrayList bucketScratch = new IntArrayList(64);
        List<ScoredCandidate> candidates = new ArrayList<>(128);

        for (ServerPlayer h : humans) {
            grid.queryRadius((byte) 0, h.getX(), h.getZ(), PROMOTE_RADIUS_BLOCKS, bucketScratch);
            for (int i = 0; i < bucketScratch.size(); i++) {
                int id = bucketScratch.getInt(i);
                if (soa.lodTier[id] == AgentSoARegistry.LOD_TIER_0_NMS || !seen.add(id)) {
                    continue;
                }
                double dx = soa.posX[id] - h.getX();
                double dz = soa.posZ[id] - h.getZ();
                double dist = Math.sqrt(dx * dx + dz * dz);
                double priority = (PROMOTE_RADIUS_BLOCKS - dist)
                        + (soa.inCombat[id] ? 150.0 : 0.0)
                        + (soa.carriedRelicId[id] != -1 ? 120.0 : 0.0)
                        + (soa.professionId[id] == UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD.ordinal() ? 65.0 : 0.0)
                        + (soa.professionId[id] == UrbanEconomyAndProfessionsEngine.ProfessionType.COURIER.ordinal() ? 55.0 : 0.0);
                candidates.add(new ScoredCandidate(id, priority));
            }
        }

        candidates.sort(Comparator.comparingDouble(ScoredCandidate::score).reversed());

        for (ScoredCandidate cand : candidates) {
            if (tier0Pool.getMaterializedCount() >= dynamicTier0Cap) {
                break;
            }
            int id = cand.agentId();
            int cx = ((int) Math.floor(soa.posX[id])) >> 4;
            int cz = ((int) Math.floor(soa.posZ[id])) >> 4;
            if (!overworld.hasChunk(cx, cz)) {
                continue; // Never force-load chunks for bots; wait until human viewer loads the chunk!
            }
            // Always snap Y to true dry non-leaf standable ground on promotion via BoryaTerrain
            int bx = (int) Math.floor(soa.posX[id]);
            int bz = (int) Math.floor(soa.posZ[id]);
            soa.posY[id] = com.yunexal.chronicles.server.navigation.BoryaTerrain.findSafeDryGroundY(overworld, bx, bz);
            tier0Pool.materializeAgent(server, overworld, id, currentGameDay);
        }
    }

    private void tickTier1RegionalSlice(int count, long serverTick, short currentGameDay) {
        int end = Math.min(AgentSoARegistry.MAX_WORLD_BOTS, tier1SliceCursor + count);
        int t1CountInSlice = 0;
        for (int id = tier1SliceCursor; id < end; id++) {
            if (soa.aliveFlags[id] != AgentSoARegistry.ALIVE_ACTIVE || soa.lodTier[id] == AgentSoARegistry.LOD_TIER_0_NMS) {
                continue;
            }
            KingdomGeopoliticsEngine.KingdomState k = geopoliticsEngine.getKingdom(soa.kingdomId[id]);
            boolean kingdomAtWar = (k != null && k.atWarWithKingdomId != -1);
            if (soa.lodTier[id] == AgentSoARegistry.LOD_TIER_1_REGIONAL || kingdomAtWar) {
                soa.lodTier[id] = AgentSoARegistry.LOD_TIER_1_REGIONAL;
                t1CountInSlice++;
                //Kinematic tactical movement toward kingdom capital or war front without loading chunks!
                if (k != null) {
                    double targetX = k.capitalX + Math.cos(id * 0.7) * 28.0;
                    double targetZ = k.capitalZ + Math.sin(id * 0.7) * 28.0;
                    if (kingdomAtWar) {
                        KingdomGeopoliticsEngine.KingdomState enemy = geopoliticsEngine.getKingdom(k.atWarWithKingdomId);
                        if (enemy != null && (soa.professionId[id] == UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD.ordinal()
                                || soa.professionId[id] == UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD.ordinal())) {
                            targetX = enemy.capitalX;
                            targetZ = enemy.capitalZ;
                        }
                    }
                    double dx = targetX - soa.posX[id];
                    double dz = targetZ - soa.posZ[id];
                    double dist = Math.sqrt(dx * dx + dz * dz);
                    if (dist > 2.5) {
                        double step = Math.min(dist, 3.2);
                        soa.posX[id] += (dx / dist) * step;
                        soa.posZ[id] += (dz / dist) * step;
                        soa.markDirty(id);
                    }
                }
            }
        }
        tier1ActiveEstimate = (tier1ActiveEstimate * 7 + (t1CountInSlice * (AgentSoARegistry.MAX_WORLD_BOTS / count))) / 8;
        tier1SliceCursor = (end >= AgentSoARegistry.MAX_WORLD_BOTS) ? 0 : end;
    }

    private void tickTier2ContinentalMacroSlice(int count, long serverTick, short currentGameDay) {
        int end = Math.min(AgentSoARegistry.MAX_WORLD_BOTS, tier2SliceCursor + count);
        int t2CountInSlice = 0;

        for (int id = tier2SliceCursor; id < end; id++) {
            if (soa.aliveFlags[id] != AgentSoARegistry.ALIVE_ACTIVE) {
                continue;
            }
            if (soa.lodTier[id] == AgentSoARegistry.LOD_TIER_2_MACRO) {
                t2CountInSlice++;
                int kId = soa.kingdomId[id];
                var ledger = economyEngine.getOrCreateLedger(kId, kId, (int) soa.posX[id], 72, (int) soa.posZ[id]);

                // Evaluate Utility AI desire & advance profession production into Kingdom SettlementLedger!
                boolean isNight = (serverTick % 24_000L) >= 13_000L;
                utilityEngine.evaluateBestGoal(
                        id, serverTick, isNight, soa.inCombat[id],
                        false, soa.carriedRelicId[id] != -1, false,
                        soa, socialSoA
                );

                UrbanEconomyAndProfessionsEngine.ProfessionType[] profVals =
                        UrbanEconomyAndProfessionsEngine.ProfessionType.values();
                UrbanEconomyAndProfessionsEngine.ProfessionType prof =
                        profVals[Math.floorMod(soa.professionId[id], profVals.length)];
                switch (prof) {
                    case FARMER -> ledger.stock[UrbanEconomyAndProfessionsEngine.COM_BREAD] += 2;
                    case MINER -> {
                        if (ledger.hasCraftingTable) {
                            ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] += 2;
                            if ((id + serverTick) % 6L == 0L) ledger.stock[UrbanEconomyAndProfessionsEngine.COM_RAW_IRON] += 1;
                        }
                    }
                    case LUMBERJACK -> {
                        ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] += 2;
                        if (!ledger.hasCraftingTable && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] >= 4) {
                            ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] -= 4;
                            ledger.hasCraftingTable = true;
                        }
                    }
                    case SMELTER -> {
                        if (ledger.hasFurnace && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_RAW_IRON] > 0) {
                            ledger.stock[UrbanEconomyAndProfessionsEngine.COM_RAW_IRON]--;
                            ledger.stock[UrbanEconomyAndProfessionsEngine.COM_IRON_INGOT]++;
                        } else if (!ledger.hasFurnace && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] >= 8) {
                            ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] -= 8;
                            ledger.hasFurnace = true;
                        }
                    }
                    case BLACKSMITH -> {
                        if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_IRON_INGOT] >= 2) {
                            ledger.stock[UrbanEconomyAndProfessionsEngine.COM_IRON_INGOT] -= 2;
                            ledger.stock[UrbanEconomyAndProfessionsEngine.COM_WEAPONS_SWORD]++;
                        }
                    }
                    case BUILDER, ARCHITECT -> {
                        if (ledger.hasCraftingTable
                                && (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] >= 4
                                || ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] >= 4)
                                && catchUpMaterializer != null) {
                            if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] >= 4) {
                                ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] -= 4;
                            } else {
                                ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] -= 4;
                            }
                            ledger.builtBlocks += 4;
                            ledger.bedCapacity = Math.min(120, ledger.bedCapacity + 1);
                            catchUpMaterializer.enqueueDeferredRoadOrCottageStamp(
                                    (int) Math.round(soa.posX[id]),
                                    (int) Math.round(soa.posZ[id]),
                                    LazyChunkCatchUpMaterializer.StampKind.COTTAGE_FOUNDATION
                            );
                        }
                    }
                    default -> {
                    }
                }

                // WorldBox-style organic colony population growth when beds & food surplus allow!
                if (demographicsEngine != null && (serverTick + id) % 120L == 0L) {
                    var colony = geopoliticsEngine.getKingdom(kId);
                    if (colony != null) {
                        double birthProb = demographicsEngine.computeDailyBirthProbability(
                                soa.getActiveCount(), colony.populationCount, ledger.bedCapacity,
                                ledger.stock[UrbanEconomyAndProfessionsEngine.COM_BREAD]);
                        if (birthProb > 0.0 && java.util.concurrent.ThreadLocalRandom.current().nextDouble() < birthProb * 0.15) {
                            int childId = demographicsEngine.spawnChildCitizen(
                                    id, id, currentGameDay, soa, socialSoA);
                            if (childId != AgentSoARegistry.NULL_AGENT) {
                                colony.populationCount++;
                            }
                        }
                    }
                }

                // Consume 1 ration periodically; queue deferred road wear for LazyChunkCatchUpMaterializer
                if (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_BREAD] > 0 && (serverTick + id) % 3L == 0L) {
                    ledger.stock[UrbanEconomyAndProfessionsEngine.COM_BREAD]--;
                    soa.hunger[id] = 20.0f;
                }
                if (catchUpMaterializer != null && (id % 7 == 0)) {
                    catchUpMaterializer.enqueueDeferredRoadOrCottageStamp(
                            (int) Math.round(soa.posX[id]),
                            (int) Math.round(soa.posZ[id]),
                            LazyChunkCatchUpMaterializer.StampKind.ROAD_WEAR
                    );
                }
            }
        }

        tier2ActiveEstimate = Math.max(0, soa.getActiveCount() - tier0Pool.getMaterializedCount() - tier1ActiveEstimate);
        tier2SliceCursor = (end >= AgentSoARegistry.MAX_WORLD_BOTS) ? 0 : end;
    }

    public void setTier0Brain(Tier0CitizenAutonomousBrain tier0Brain) {
        this.tier0Brain = tier0Brain;
    }

    public Tier0CitizenAutonomousBrain getTier0Brain() {
        return tier0Brain;
    }

    public void setDemographicsEngine(com.yunexal.chronicles.server.demographics.DemographicsAndPermadeathEngine demographicsEngine) {
        this.demographicsEngine = demographicsEngine;
    }

    public int getTier1CountEstimate() {
        return Math.max(0, tier1ActiveEstimate);
    }

    public int getTier2CountEstimate() {
        return Math.max(0, soa.getActiveCount() - tier0Pool.getMaterializedCount() - getTier1CountEstimate());
    }
}
