package com.yunexal.chronicles.server.lod;

import com.yunexal.chronicles.server.airborne.AirborneFlightSoA;
import com.yunexal.chronicles.server.airborne.ElytraPidAutopilot;
import com.yunexal.chronicles.server.airborne.OrbitalMaceCombatFSM;
import com.yunexal.chronicles.server.building.SettlementArchitectureManager;
import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.cognition.CitizenThoughtRecorder;
import com.yunexal.chronicles.server.cognition.UtilityAiAndGoapEngine;
import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.economy.UrbanWorldMaterializerAndJustice;
import com.yunexal.chronicles.server.geopolitics.KingdomGeopoliticsEngine;
import com.yunexal.chronicles.server.navigation.BaritoneServerPathfinder;
import com.yunexal.chronicles.server.navigation.BoryaMove;
import com.yunexal.chronicles.server.navigation.BoryaMovementMotor;
import com.yunexal.chronicles.server.navigation.BoryaRoute;
import com.yunexal.chronicles.server.navigation.BoryaTerrain;
import com.yunexal.chronicles.server.navigation.LockFreeChunkSnapshot;
import com.yunexal.chronicles.server.network.ChronicleRedisBus;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.nms.Tier0EntityPoolManager;
import com.yunexal.chronicles.server.persistence.PostgresBatchFlusher;
import com.yunexal.chronicles.server.rumors.AgentKnowledgeSoA;
import com.yunexal.chronicles.server.rumors.GlobalRumorInternTable;
import com.yunexal.chronicles.server.rumors.NamedRelicManager;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.yunexal.chronicles.server.soa.InternedNameDictionary;
import com.yunexal.chronicles.server.survival.BoryaBreakingAndEscape;
import com.yunexal.chronicles.server.survival.BoryaCraftingAndStationEngine;
import com.yunexal.chronicles.server.survival.BoryaForestryEngine;
import com.yunexal.chronicles.server.survival.BoryaMiningAndWorkshopEngine;
import com.yunexal.chronicles.server.survival.BoryaNightShelterAndBurrow;
import com.yunexal.chronicles.server.survival.BoryaTacticalCombat;
import com.yunexal.chronicles.server.turing.TuringMicroBehaviorController;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Full Borya-Powered WorldBox Empty-Inventory Survival Brain for Tier-0 Materialized Pioneers:
 *  - Emergency survival reflexes + sand/pit dig-out escape (BoryaBreakingAndEscape + DIG Baritone step-up),
 *  - Genuine 2x2 inventory crafts & 3x3 Crafting Table trips + physical Furnace smelting & 2-way Chest use,
 *  - Multi-stage architectural settlement building (Workshop Pavilion -> Timber Cottages -> Smithy -> Watchtowers -> Town Hall),
 *  - Full-tree bottom-to-top felling + sapling replanting, stepped underground mines, sand harvesting for glass windows,
 *  - Night shelter inside real built houses before emergency dirt burrows,
 *  - Live mind/thought telemetry (`CitizenThoughtRecorder`) & route inspection for `/vision`.
 */
public final class Tier0CitizenAutonomousBrain {
    private static final class BotBrainState {
        final BoryaMovementMotor.MotorState motor = new BoryaMovementMotor.MotorState();
        final BoryaNightShelterAndBurrow.BurrowState burrow = new BoryaNightShelterAndBurrow.BurrowState();
        final BoryaBreakingAndEscape.EscapeBreakState escapeBreak = new BoryaBreakingAndEscape.EscapeBreakState();
        CompletableFuture<BoryaRoute> pendingRouteFuture;
        int nextRepathTick = 0;
        int workCooldownTick = 0;
        int stuckEscalations = 0;
        BlockPos goalPos;
        BlockPos activeBreakPos;
        int breakProgressTicks = 0;
        BoryaForestryEngine.NaturalTreePlan activeTreePlan;
        int activeTreeLogIdx = 0;
        LivingEntity combatTarget;
    }

    private final AgentSoARegistry soa;
    private final InternedNameDictionary names;
    private final BoundedSocialAndPersonalitySoA socialSoA;
    private final UtilityAiAndGoapEngine utilityEngine;
    private final UrbanEconomyAndProfessionsEngine economyEngine;
    private final UrbanWorldMaterializerAndJustice worldJustice;
    private final KingdomGeopoliticsEngine geopoliticsEngine;
    private final BaritoneServerPathfinder pathfinder;
    private final BoryaMovementMotor movementMotor = new BoryaMovementMotor();
    private final SettlementArchitectureManager architectureManager;
    private final CitizenThoughtRecorder thoughtRecorder;
    private final TuringMicroBehaviorController turingMicro;
    private final AirborneFlightSoA flightSoA;
    private final ElytraPidAutopilot elytraAutopilot;
    private final OrbitalMaceCombatFSM maceFsm;
    private final NamedRelicManager relicManager;
    private final GlobalRumorInternTable rumorTable;
    private final AgentKnowledgeSoA knowledgeSoA;
    private final ChronicleRedisBus redisBus;
    private final PostgresBatchFlusher dbFlusher;

    private final Int2ObjectOpenHashMap<BotBrainState> brainStates = new Int2ObjectOpenHashMap<>(128);
    private LockFreeChunkSnapshot sharedLocalSnapshot;
    private long lastSnapshotTick = -100L;

    public Tier0CitizenAutonomousBrain(
            AgentSoARegistry soa,
            InternedNameDictionary names,
            BoundedSocialAndPersonalitySoA socialSoA,
            UtilityAiAndGoapEngine utilityEngine,
            UrbanEconomyAndProfessionsEngine economyEngine,
            UrbanWorldMaterializerAndJustice worldJustice,
            KingdomGeopoliticsEngine geopoliticsEngine,
            BaritoneServerPathfinder pathfinder,
            SettlementArchitectureManager architectureManager,
            CitizenThoughtRecorder thoughtRecorder,
            TuringMicroBehaviorController turingMicro,
            AirborneFlightSoA flightSoA,
            ElytraPidAutopilot elytraAutopilot,
            OrbitalMaceCombatFSM maceFsm,
            NamedRelicManager relicManager,
            GlobalRumorInternTable rumorTable,
            AgentKnowledgeSoA knowledgeSoA,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher
    ) {
        this.soa = soa;
        this.names = names;
        this.socialSoA = socialSoA;
        this.utilityEngine = utilityEngine;
        this.economyEngine = economyEngine;
        this.worldJustice = worldJustice;
        this.geopoliticsEngine = geopoliticsEngine;
        this.pathfinder = pathfinder;
        this.architectureManager = architectureManager;
        this.thoughtRecorder = thoughtRecorder;
        this.turingMicro = turingMicro;
        this.flightSoA = flightSoA;
        this.elytraAutopilot = elytraAutopilot;
        this.maceFsm = maceFsm;
        this.relicManager = relicManager;
        this.rumorTable = rumorTable;
        this.knowledgeSoA = knowledgeSoA;
        this.redisBus = redisBus;
        this.dbFlusher = dbFlusher;
    }

    public List<BlockPos> getRemainingRoutePoints(int agentId) {
        BotBrainState st = brainStates.get(agentId);
        if (st == null || st.motor.route == null || st.motor.route.isEmpty()) {
            return List.of();
        }
        List<BoryaMove> moves = st.motor.route.moves();
        int start = Math.max(0, st.motor.step);
        if (start >= moves.size()) return List.of();
        java.util.ArrayList<BlockPos> pts = new java.util.ArrayList<>(moves.size() - start);
        for (int i = start; i < moves.size(); i++) {
            pts.add(moves.get(i).to());
        }
        return pts;
    }

    public BlockPos getGoalPos(int agentId) {
        BotBrainState st = brainStates.get(agentId);
        return st != null ? st.goalPos : null;
    }

    public void tickAllTier0Brains(
            Tier0EntityPoolManager tier0Pool,
            ServerLevel overworld,
            long serverTick,
            short currentGameDay
    ) {
        var activeBots = tier0Pool.getActiveBotsView();
        if (activeBots.isEmpty()) {
            brainStates.clear();
            return;
        }

        if (serverTick - lastSnapshotTick >= 12L || sharedLocalSnapshot == null) {
            ServerPlayer anchorHuman = null;
            for (ServerPlayer p : overworld.getServer().getPlayerList().getPlayers()) {
                if (!(p instanceof ChronicleBotEntity) && p.serverLevel() == overworld) {
                    anchorHuman = p;
                    break;
                }
            }
            if (anchorHuman != null) {
                sharedLocalSnapshot = LockFreeChunkSnapshot.captureRegion(
                        overworld, anchorHuman.getBlockX(), anchorHuman.getBlockZ(), 8);
                lastSnapshotTick = serverTick;
            }
        }

        brainStates.keySet().removeIf(id -> !activeBots.containsKey(id));

        for (Int2ObjectMap.Entry<ChronicleBotEntity> entry : activeBots.int2ObjectEntrySet()) {
            int agentId = entry.getIntKey();
            ChronicleBotEntity bot = entry.getValue();
            if (soa.aliveFlags[agentId] != AgentSoARegistry.ALIVE_ACTIVE || bot.isDeadOrDying()) {
                continue;
            }
            tickSinglePioneerBrain(bot, agentId, overworld, serverTick, currentGameDay);
        }
    }

    private void tickSinglePioneerBrain(
            ChronicleBotEntity bot,
            int agentId,
            ServerLevel level,
            long serverTick,
            short currentGameDay
    ) {
        BotBrainState st = brainStates.computeIfAbsent(agentId, k -> new BotBrainState());
        UrbanEconomyAndProfessionsEngine.ProfessionType[] profVals =
                UrbanEconomyAndProfessionsEngine.ProfessionType.values();
        UrbanEconomyAndProfessionsEngine.ProfessionType prof =
                profVals[Math.floorMod(soa.professionId[agentId], profVals.length)];

        KingdomGeopoliticsEngine.KingdomState colony = geopoliticsEngine.getKingdom(soa.kingdomId[agentId]);
        String colonyName = colony != null ? colony.nameUk : "Диких Земель";
        String fullName = names.formatFullDisplayName(soa.firstNameId[agentId], soa.dynastyNameId[agentId]);
        var ledger = (colony != null)
                ? economyEngine.getOrCreateLedger(colony.kingdomId, colony.kingdomId, colony.capitalX, 72, colony.capitalZ)
                : null;

        // 0. TOP PRIORITY: Borya Emergency Survival Reflexes (fire -> water, lava/cactus step-out, sand/pit dig-out!)
        if (BoryaBreakingAndEscape.tickEmergencySurvivalReflex(
                bot, level, economyEngine, st.escapeBreak, st.burrow.insideBurrow)) {
            thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_ESCAPE_DIG,
                    "Рятуюся з перешкоди",
                    bot.isOnFire() ? "Горю! Біжу швидше до води загасити полум'я!"
                            : "Застряг у природній ямі або піску — прокопую собі вихід нагору!",
                    st.escapeBreak.breakingPos != null ? st.escapeBreak.breakingPos : bot.blockPosition(),
                    serverTick);
            return;
        }

        // Heal naturally if holding bread
        if ((serverTick + agentId) % 20L == 0L && bot.getHealth() < bot.getMaxHealth() - 2.0f
                && BoryaCraftingAndStationEngine.consumeItem(bot, Items.BREAD, 1)) {
            bot.heal(5.0f);
        }

        // 1. Genuine 2x2 Crafting & Physical Workstation Interactions (Crafting Table / Furnace / Chest!)
        if ((serverTick + agentId) % 16L == 0L && colony != null && ledger != null) {
            var craftRes = BoryaCraftingAndStationEngine.tickGenuineCraftingAndStations(
                    bot, agentId, prof, colony, ledger, economyEngine, turingMicro, level, serverTick);
            if (craftRes.performed()) {
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_CRAFT_STATION,
                        "Крафчу біля верстака", craftRes.descriptionUk(),
                        craftRes.stationUsed() != null ? craftRes.stationUsed() : bot.blockPosition(), serverTick);
            }
            var furnRes = BoryaMiningAndWorkshopEngine.tickPhysicalColonyFurnace(
                    bot, level, colony.capitalX, colony.capitalZ, ledger);
            if (furnRes.performed()) {
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_CRAFT_STATION,
                        "Працюю коло печі", furnRes.descriptionUk(), furnRes.stationUsed(), serverTick);
            }
            BlockPos chestPos = BoryaMiningAndWorkshopEngine.findNearestColonyChest(
                    level, bot.blockPosition(), colony.capitalX, colony.capitalZ, ledger);
            if (chestPos != null && bot.blockPosition().distManhattan(chestPos) <= 5) {
                var chRes = BoryaMiningAndWorkshopEngine.interactWithPhysicalChest(bot, prof, level, chestPos, ledger);
                if (chRes.performed()) {
                    thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_CRAFT_STATION,
                            "Складська скриня", chRes.descriptionUk(), chestPos, serverTick);
                }
            }
        }

        // Consume completed async BoryaRoute when ready
        if (st.pendingRouteFuture != null && st.pendingRouteFuture.isDone()) {
            try {
                BoryaRoute computed = st.pendingRouteFuture.getNow(BoryaRoute.NONE);
                st.motor.acceptNewRoute(computed);
                if (computed != null && !computed.isEmpty()) {
                    st.stuckEscalations = 0;
                }
            } catch (Exception ignored) {
                st.motor.clearRoute();
            }
            st.pendingRouteFuture = null;
        }

        turingMicro.tickDelayedLocalChat(bot, agentId, fullName, serverTick);
        if (bot.onGround() && bot.getDeltaMovement().horizontalDistanceSqr() > 0.008 && ((serverTick + agentId) % 10L == 0L)) {
            worldJustice.onCitizenFootstep(level, bot.blockPosition().below(), 2);
        }

        // 2. Tactical Combat
        if ((serverTick + agentId) % 10L == 0L) {
            st.combatTarget = scanLocalThreat(bot, agentId, prof, colony);
            soa.inCombat[agentId] = st.combatTarget != null && st.combatTarget.isAlive();
        }

        if (st.combatTarget != null && st.combatTarget.isAlive() && bot.distanceToSqr(st.combatTarget) <= 32.0 * 32.0) {
            selectBestWeaponInInventory(bot);
            if (hasMaceInHotbar(bot) && ElytraPidAutopilot.hasUsableElytraEquipped(bot)) {
                boolean handled = maceFsm.tickMaceCombat(
                        bot, agentId, st.combatTarget, soa.kingdomId[agentId],
                        currentGameDay, serverTick, redisBus, dbFlusher,
                        (attacker, id, victim, dmg) -> relicManager.checkMaceHitAscension(
                                soa, id, attacker.getMainHandItem(), dmg, fullName,
                                currentGameDay, rumorTable, knowledgeSoA, redisBus, dbFlusher
                        )
                );
                if (handled) {
                    thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_COMBAT,
                            "Повітряна атака булавою!", "Злітаю й б'ю ворога з неба за " + colonyName + "!",
                            st.combatTarget.blockPosition(), serverTick);
                    return;
                }
            }
            BoryaTacticalCombat.tickTacticalCombat(
                    bot, agentId, st.combatTarget, hasCraftedWeapon(bot), socialSoA, turingMicro, colonyName, serverTick);
            thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_COMBAT,
                    hasCraftedWeapon(bot) ? "Бій із загрозою" : "Тікаю без зброї!",
                    hasCraftedWeapon(bot) ? "Бороню поселення від ворогів!" : "У мене немає меча — треба відступати!",
                    st.combatTarget.blockPosition(), serverTick);
            return;
        } else if (flightSoA.macePhase[agentId] != AirborneFlightSoA.MACE_IDLE) {
            maceFsm.restoreElytraIfSwapped(bot, agentId);
            flightSoA.macePhase[agentId] = AirborneFlightSoA.MACE_IDLE;
        }

        // 3. Night Shelter (Prefers REAL completed House over dirt burrow!)
        boolean isCivilian = prof != UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD
                && prof != UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD;
        if (isCivilian && (!hasCraftedWeapon(bot) || st.burrow.insideBurrow)) {
            boolean panicLowHp = bot.getHealth() < bot.getMaxHealth() * 0.35f;
            if (BoryaNightShelterAndBurrow.tickNightBurrowOrShelter(
                    bot, level, st.burrow, economyEngine, ledger, panicLowHp)) {
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_SHELTER,
                        st.burrow.insideBurrow ? "Тимчасова нора на ніч" : "Відпочиваю в хаті під дахом",
                        st.burrow.insideBurrow ? "Ще бракує хат — сховався у норі до світанку."
                                : "Тепло й безпечно в хаті за зачиненими дверима!",
                        bot.blockPosition(), serverTick);
                return;
            }
        }

        // 4. Airborne Patrol if Elytra legitimately owned
        if (ElytraPidAutopilot.hasUsableElytraEquipped(bot) && colony != null) {
            if (bot.isFallFlying() || level.canSeeSky(bot.blockPosition().above())) {
                double patrolAngle = (serverTick * 0.018) + agentId;
                double destX = colony.capitalX + Math.cos(patrolAngle) * 52.0;
                double destZ = colony.capitalZ + Math.sin(patrolAngle) * 52.0;
                double destY = BoryaTerrain.findSafeDryGroundY(level, (int) destX, (int) destZ) + 24.0;
                if (elytraAutopilot.tickCruiseFlight(
                        bot, agentId, destX, destY, destZ, soa.kingdomId[agentId],
                        currentGameDay, serverTick, dbFlusher)) {
                    thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_COMBAT,
                            "Повітряний патруль кордонів", "Оглядаю володіння " + colonyName + " з висоти.",
                            BlockPos.containing(destX, destY, destZ), serverTick);
                    return;
                }
            }
        }

        // 5. Peace crouch near crouching humans
        for (ServerPlayer human : level.getServer().getPlayerList().getPlayers()) {
            if (!(human instanceof ChronicleBotEntity) && human.serverLevel() == level
                    && human.isShiftKeyDown() && human.distanceToSqr(bot) <= 25.0) {
                turingMicro.tickPeacefulHumanGreeting(bot, agentId, human, colonyName, serverTick);
                return;
            }
        }

        // 6. Physical World Work (Tree Felling, Sand/Mining Shaft, Farming, Proper House Construction)
        if (tickSurvivalPhysicalWork(bot, agentId, prof, colony, ledger, level, st, serverTick)) {
            return;
        }

        // 7. Borya Movement Motor (with artificial-block anti-grief shield & sand top-down clearing!)
        BoryaMovementMotor.TickStatus status = movementMotor.tick(bot, st.motor, economyEngine::isArtificialBlock);
        if (status == BoryaMovementMotor.TickStatus.MOVING) {
            return;
        }
        if (status == BoryaMovementMotor.TickStatus.STUCK_NEED_REPATH) {
            st.motor.clearRoute();
            st.stuckEscalations++;
            st.nextRepathTick = (int) serverTick + 2;
        }

        // 8. Async Baritone Path Selection & Planning
        if (serverTick >= st.nextRepathTick && sharedLocalSnapshot != null && st.pendingRouteFuture == null) {
            if (status == BoryaMovementMotor.TickStatus.ARRIVED || st.goalPos == null
                    || st.motor.bannedEdges.size() >= 6 || st.stuckEscalations >= 2) {
                st.goalPos = pickSurvivalWaypoint(bot, agentId, prof, colony, colonyName, ledger, level, st, serverTick);
                st.motor.bannedEdges.clear();
                st.stuckEscalations = 0;
            }
            boolean hasPick = hasAnyPickaxe(bot);
            var caps = BaritoneServerPathfinder.AgentToolCapabilities.inspect(
                    bot,
                    true, // EVERY citizen can break natural sand/gravel/dirt/leaves to escape craters & cliffs!
                    hasPick && (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.MINER
                            || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER),
                    BoryaCraftingAndStationEngine.countPlanks(bot) >= 4
                            || BoryaCraftingAndStationEngine.countItem(bot, Items.COBBLESTONE) >= 4,
                    economyEngine::isArtificialBlock
            );
            st.pendingRouteFuture = pathfinder.computeRouteAsync(
                    sharedLocalSnapshot,
                    bot.blockPosition(),
                    st.goalPos,
                    caps,
                    java.util.Set.copyOf(st.motor.bannedEdges)
            );
            st.nextRepathTick = (int) serverTick + ThreadLocalRandom.current().nextInt(18, 45);
        } else {
            bot.applySimulatedInputs(0.0f, 0.0f, bot.isInWater(), false, false);
        }
    }

    private boolean tickSurvivalPhysicalWork(
            ChronicleBotEntity bot,
            int agentId,
            UrbanEconomyAndProfessionsEngine.ProfessionType prof,
            KingdomGeopoliticsEngine.KingdomState colony,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger,
            ServerLevel level,
            BotBrainState st,
            long serverTick
    ) {
        if (colony == null || ledger == null) return false;

        // Continue an in-progress timed block break (exact Borya Breaking ticks!)
        if (st.activeBreakPos != null) {
            BlockState bs = level.getBlockState(st.activeBreakPos);
            if (bs.isAir() || bot.blockPosition().distManhattan(st.activeBreakPos) > 6 || economyEngine.isArtificialBlock(st.activeBreakPos)) {
                level.destroyBlockProgress(bot.getId(), st.activeBreakPos, -1);
                st.activeBreakPos = null;
                st.breakProgressTicks = 0;
            } else {
                BoryaBreakingAndEscape.selectBestToolFor(bot, bs);
                turingMicro.updateSmoothLook(bot, agentId,
                        st.activeBreakPos.getX() + 0.5, st.activeBreakPos.getY() + 0.5, st.activeBreakPos.getZ() + 0.5);
                bot.clearInputs();
                bot.swing(InteractionHand.MAIN_HAND, true);
                int requiredTicks = Math.min(72, BoryaBreakingAndEscape.computeVanillaBreakTicks(
                        level, st.activeBreakPos, bs, bot.getMainHandItem(), bot.onGround()));
                st.breakProgressTicks++;
                int stage = Math.min(9, (st.breakProgressTicks * 9) / Math.max(1, requiredTicks));
                level.destroyBlockProgress(bot.getId(), st.activeBreakPos, stage);
                if (st.breakProgressTicks >= requiredTicks) {
                    boolean wasIron = bs.is(Blocks.IRON_ORE) || bs.is(Blocks.DEEPSLATE_IRON_ORE);
                    boolean wasCoal = bs.is(Blocks.COAL_ORE) || bs.is(Blocks.DEEPSLATE_COAL_ORE);
                    boolean wasSand = bs.is(Blocks.SAND) || bs.is(Blocks.RED_SAND);
                    level.destroyBlock(st.activeBreakPos, true, bot);
                    level.destroyBlockProgress(bot.getId(), st.activeBreakPos, -1);
                    BoryaBreakingAndEscape.collectNearbyDrops(bot, level, st.activeBreakPos, 2.8);
                    if (wasIron) ledger.stock[UrbanEconomyAndProfessionsEngine.COM_RAW_IRON] += 1;
                    if (wasCoal) ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COAL] += 1;
                    if (wasSand) ledger.stock[UrbanEconomyAndProfessionsEngine.COM_SAND] += 1;

                    if (st.activeTreePlan != null && st.activeBreakPos.equals(st.activeTreePlan.orderedLogsBottomUp().getLast())) {
                        BoryaForestryEngine.replantSaplingAtStump(level, st.activeTreePlan.stumpPos(), st.activeTreePlan.logBlockType());
                        st.activeTreePlan = null;
                        st.activeTreeLogIdx = 0;
                    }
                    st.activeBreakPos = null;
                    st.breakProgressTicks = 0;
                    st.workCooldownTick = (int) serverTick + 5;
                }
                return true;
            }
        }

        if (serverTick < st.workCooldownTick) {
            return false;
        }

        // Priority 1: Continue active whole-tree bottom-to-top felling plan!
        if (st.activeTreePlan != null) {
            var logs = st.activeTreePlan.orderedLogsBottomUp();
            while (st.activeTreeLogIdx < logs.size()) {
                BlockPos nextLog = logs.get(st.activeTreeLogIdx);
                if (!level.getBlockState(nextLog).is(st.activeTreePlan.logBlockType())) {
                    st.activeTreeLogIdx++;
                    continue;
                }
                if (bot.blockPosition().distManhattan(nextLog) <= 6) {
                    st.activeBreakPos = nextLog;
                    st.breakProgressTicks = 0;
                    st.activeTreeLogIdx++;
                    thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_FORESTRY,
                            "Валка дерева", "Спилюю стовбур знизу догори й пересаджу саджанець!", nextLog, serverTick);
                    return true;
                }
                break;
            }
            if (st.activeTreeLogIdx >= logs.size()) {
                BoryaForestryEngine.replantSaplingAtStump(level, st.activeTreePlan.stumpPos(), st.activeTreePlan.logBlockType());
                st.activeTreePlan = null;
                st.activeTreeLogIdx = 0;
            }
        }

        // Priority 2: Start BoryaForestryEngine felling when needing wood or Lumberjack
        boolean needsWood = !BoryaCraftingAndStationEngine.hasAnyPrimaryTool(bot)
                || !ledger.hasCraftingTable
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.LUMBERJACK
                || ((prof == UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT)
                && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] < 18
                && BoryaCraftingAndStationEngine.countLogs(bot) < 4);

        if (needsWood) {
            BlockPos base = bot.blockPosition();
            for (int dy = 0; dy <= 2; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        BlockPos check = base.offset(dx, dy, dz);
                        BoryaForestryEngine.NaturalTreePlan plan = BoryaForestryEngine.analyzeNaturalTree(level, check, economyEngine);
                        if (plan != null) {
                            st.activeTreePlan = plan;
                            st.activeTreeLogIdx = 1;
                            st.activeBreakPos = plan.orderedLogsBottomUp().getFirst();
                            st.breakProgressTicks = 0;
                            thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_FORESTRY,
                                    "Рубаю дерево", "Добра береза чи дуб — зберу весь ліс та посаджу саджанець!",
                                    st.activeBreakPos, serverTick);
                            return true;
                        }
                    }
                }
            }
        }

        // Priority 3: Stepped Underground Staircase Mine Shaft (Miners / Furnace stone seekers)
        if (hasAnyPickaxe(bot) && (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.MINER || !ledger.hasFurnace)) {
            BlockPos shaftBlock = BoryaMiningAndWorkshopEngine.findNextStaircaseMineBlock(
                    level, colony.capitalX, colony.capitalZ, economyEngine);
            if (shaftBlock != null && bot.blockPosition().distManhattan(shaftBlock) <= 5) {
                st.activeBreakPos = shaftBlock;
                st.breakProgressTicks = 0;
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_MINING,
                        "Копаю східчасту шахту", "Спускаюся нижче за каменем, вугіллям і залізною рудою!",
                        shaftBlock, serverTick);
                return true;
            }
        }

        // Priority 4: Harvest Sand cleanly for smelting Glass Panes into real house windows!
        if (ledger.hasFurnace && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_GLASS] < 16
                && BoryaCraftingAndStationEngine.countItem(bot, Items.SAND) < 8) {
            BlockPos base = bot.blockPosition();
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        BlockPos p = base.offset(dx, dy, dz);
                        BlockState bs = level.getBlockState(p);
                        if ((bs.is(Blocks.SAND) || bs.is(Blocks.RED_SAND)) && !economyEngine.isArtificialBlock(p)
                                && !BoryaTerrain.wet(level, p.above())) {
                            st.activeBreakPos = p;
                            st.breakProgressTicks = 0;
                            thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_MINING,
                                    "Накопую пісок", "Зберу піску — виплавимо прозорі шибки у вікна для хат!",
                                    p, serverTick);
                            return true;
                        }
                    }
                }
            }
        }

        // Priority 5: Farmers with Hoe
        if (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.FARMER && hasAnyHoe(bot)) {
            BlockPos feet = bot.blockPosition();
            BlockState atFeet = level.getBlockState(feet);
            if (atFeet.is(Blocks.SHORT_GRASS) || atFeet.is(Blocks.TALL_GRASS)) {
                bot.swing(InteractionHand.MAIN_HAND, true);
                level.destroyBlock(feet, true, bot);
                BoryaBreakingAndEscape.collectNearbyDrops(bot, level, feet, 2.5);
                st.workCooldownTick = (int) serverTick + 10;
                return true;
            }
            if (atFeet.getBlock() instanceof CropBlock crop && crop.isMaxAge(atFeet)) {
                bot.swing(InteractionHand.MAIN_HAND, true);
                level.destroyBlock(feet, true, bot);
                BoryaBreakingAndEscape.collectNearbyDrops(bot, level, feet, 2.5);
                st.workCooldownTick = (int) serverTick + 10;
                return true;
            }
            BlockPos below = feet.below();
            if (level.getBlockState(below).is(Blocks.GRASS_BLOCK) && level.getBlockState(feet).isAir()
                    && BoryaCraftingAndStationEngine.consumeItem(bot, Items.WHEAT_SEEDS, 1)) {
                bot.swing(InteractionHand.MAIN_HAND, true);
                level.setBlock(below, Blocks.FARMLAND.defaultBlockState(), 3);
                level.setBlock(feet, Blocks.WHEAT.defaultBlockState(), 3);
                st.workCooldownTick = (int) serverTick + 18;
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_FARMING,
                        "Засіваю пшеницю", "Скільки хліба з цього поля спечемо для поселення!", feet, serverTick);
                return true;
            }
        }

        // Priority 6: Proper Multi-Part Architectural Building (Houses, Workshop, Smithy, Watchtower, Town Hall!)
        boolean actsAsBuilder = (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT
                || (ledger.shelterHomes.isEmpty() && ledger.hasCraftingTable
                && prof != UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD
                && prof != UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD));

        if (actsAsBuilder && ledger.hasCraftingTable) {
            SettlementArchitectureManager.SettlementBuildPlot plot = architectureManager.getOrPlanActivePlot(level, colony, ledger);
            if (plot != null && !plot.completed) {
                BlockPos center = plot.interiorAnchor();
                if (bot.blockPosition().distManhattan(center) <= 10) {
                    turingMicro.updateSmoothLook(bot, agentId, center.getX() + 0.5, center.getY() + 1.0, center.getZ() + 0.5);
                    if (architectureManager.advancePlotConstructionStep(
                            level, bot, colony, ledger, economyEngine, geopoliticsEngine, plot)) {
                        st.workCooldownTick = (int) serverTick + 7;
                        thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_BUILDING,
                                "Будую: " + plot.type.displayNameUk,
                                "Зводжу " + plot.type.displayNameUk + " (" + plot.nextStepIdx + "/" + plot.steps.size()
                                        + "): фундамент, вікна, двері та дах!",
                                center, serverTick);
                        return true;
                    }
                }
            }
        }

        return false;
    }

    private BlockPos pickSurvivalWaypoint(
            ChronicleBotEntity bot,
            int agentId,
            UrbanEconomyAndProfessionsEngine.ProfessionType prof,
            KingdomGeopoliticsEngine.KingdomState colony,
            String colonyName,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger,
            ServerLevel level,
            BotBrainState st,
            long serverTick
    ) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        int centerX = colony != null ? colony.capitalX : bot.getBlockX();
        int centerZ = colony != null ? colony.capitalZ : bot.getBlockZ();

        // A. Night -> walk cleanly indoors through the door of a completed built House!
        boolean isCivilian = prof != UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD
                && prof != UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD;
        if (isCivilian && ledger != null && BoryaNightShelterAndBurrow.isNightOrStorm(level)) {
            BlockPos builtHome = BoryaNightShelterAndBurrow.findNearestBuiltHouseShelter(bot.blockPosition(), ledger);
            if (builtHome != null && level.hasChunk(builtHome.getX() >> 4, builtHome.getZ() >> 4)) {
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_SHELTER,
                        "Іду ночувати до хати", "Настала ніч — хутчіш у теплу хату під дах!", builtHome, serverTick);
                return builtHome;
            }
        }

        // B. Walk directly to colony's Crafting Table when crafting tools/station/doors/stairs/bread!
        if (colony != null && ledger != null && ledger.hasCraftingTable
                && BoryaCraftingAndStationEngine.needsToVisitCraftingTable(bot, prof, ledger)) {
            BlockPos tablePos = BoryaCraftingAndStationEngine.resolveStationPos(
                    level, ledger.craftingTablePos, colony.capitalX, colony.capitalZ, Blocks.CRAFTING_TABLE);
            if (tablePos != null) {
                BlockPos stand = standNextTo(level, tablePos);
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_CRAFT_STATION,
                        "Йду до верстака", "Час скрафтити потрібне спорядження та деталі для хат!", stand, serverTick);
                return stand;
            }
        }

        // C. Walk to Furnace when carrying raw iron / sand (to smelt glass!) or as Smelter
        if (colony != null && ledger != null && BoryaMiningAndWorkshopEngine.needsFurnaceRun(bot, prof, ledger)) {
            BlockPos fPos = BoryaMiningAndWorkshopEngine.findNearestColonyFurnace(
                    level, bot.blockPosition(), colony.capitalX, colony.capitalZ, ledger);
            if (fPos != null) {
                BlockPos stand = standNextTo(level, fPos);
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_CRAFT_STATION,
                        "Йду до печі", "Несу руду або пісок до печі — виплавимо злитки і скло!", stand, serverTick);
                return stand;
            }
        }

        // D. Walk to Colony Chest to store surplus OR withdraw wood/cobble/glass for building
        if (colony != null && ledger != null && BoryaMiningAndWorkshopEngine.needsChestRun(bot, prof, ledger)) {
            BlockPos chPos = BoryaMiningAndWorkshopEngine.findNearestColonyChest(
                    level, bot.blockPosition(), colony.capitalX, colony.capitalZ, ledger);
            if (chPos != null) {
                BlockPos stand = standNextTo(level, chPos);
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_CRAFT_STATION,
                        "Йду до скрині складу", "Зазирну в скриню: вивантажу трофеї або візьму будматеріали.", stand, serverTick);
                return stand;
            }
        }

        // E. Miners with Pickaxe head directly into the stepped underground staircase shaft
        if (colony != null && hasAnyPickaxe(bot)
                && (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.MINER || (ledger != null && !ledger.hasFurnace))) {
            BlockPos mineTarget = BoryaMiningAndWorkshopEngine.findNextStaircaseMineBlock(
                    level, colony.capitalX, colony.capitalZ, economyEngine);
            if (mineTarget != null) {
                BlockPos stand = BoryaMiningAndWorkshopEngine.computeMiningStandPos(level, mineTarget, colony.capitalX, colony.capitalZ);
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_MINING,
                        "Спускаюся в шахту", "Йду до нашої східчастої копальні по кругляк, вугілля і залізо.", stand, serverTick);
                return stand;
            }
        }

        // F. Seek natural Sand deposits when furnace is hot and settlement needs Glass Panes for windows
        if (colony != null && ledger != null && ledger.hasFurnace && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_GLASS] < 16
                && BoryaCraftingAndStationEngine.countItem(bot, Items.SAND) < 6) {
            BlockPos b = bot.blockPosition();
            for (int i = 0; i < 16; i++) {
                int rx = b.getX() + rng.nextInt(-28, 29);
                int rz = b.getZ() + rng.nextInt(-28, 29);
                if (!level.hasChunk(rx >> 4, rz >> 4)) continue;
                int ry = BoryaTerrain.findSafeDryGroundY(level, rx, rz);
                BlockPos ground = new BlockPos(rx, ry - 1, rz);
                BlockState gs = level.getBlockState(ground);
                if ((gs.is(Blocks.SAND) || gs.is(Blocks.RED_SAND)) && BoryaTerrain.standable(level, ground.above(), BoryaTerrain.PLAYER_HEIGHT)) {
                    thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_MINING,
                            "Йду по пісок для вікон", "Знайшов піщаний берег — наберу піску на скло для хат!", ground.above(), serverTick);
                    return ground.above();
                }
            }
        }

        // G. Pioneers needing wood / Lumberjacks seek verified natural trees!
        boolean seekTree = !BoryaCraftingAndStationEngine.hasAnyPrimaryTool(bot)
                || (ledger != null && !ledger.hasCraftingTable)
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.LUMBERJACK
                || ((prof == UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT)
                && ledger != null && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] < 14
                && BoryaCraftingAndStationEngine.countLogs(bot) < 4);

        if (seekTree) {
            BlockPos b = bot.blockPosition();
            for (int i = 0; i < 24; i++) {
                int rx = b.getX() + rng.nextInt(-28, 29);
                int rz = b.getZ() + rng.nextInt(-28, 29);
                if (!level.hasChunk(rx >> 4, rz >> 4)) continue;
                int ry = BoryaTerrain.findSafeDryGroundY(level, rx, rz);
                for (int dy = 0; dy <= 2; dy++) {
                    BlockPos logPos = new BlockPos(rx, ry + dy, rz);
                    if (level.getBlockState(logPos).is(BlockTags.LOGS)) {
                        var plan = BoryaForestryEngine.analyzeNaturalTree(level, logPos, economyEngine);
                        if (plan != null) {
                            BlockPos stand = BoryaForestryEngine.findStandableSpotNextToTree(level, plan.stumpPos());
                            if (stand != null) {
                                st.activeTreePlan = plan;
                                st.activeTreeLogIdx = 0;
                                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_FORESTRY,
                                        "Йду на лісозаготівлю", "Бачу хороше дерево! Треба більше колод для будівництва.", stand, serverTick);
                                return stand;
                            }
                        }
                    }
                }
            }
        }

        // H. Builders head straight to the active Colony Building Plot (if settlement has raw materials!)
        if ((prof == UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT
                || (ledger != null && ledger.shelterHomes.isEmpty()))
                && colony != null && ledger != null && ledger.hasCraftingTable
                && (ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] > 0
                || ledger.stock[UrbanEconomyAndProfessionsEngine.COM_COBBLESTONE] > 0
                || BoryaCraftingAndStationEngine.countPlanks(bot) > 0
                || BoryaCraftingAndStationEngine.countLogs(bot) > 0)) {
            SettlementArchitectureManager.SettlementBuildPlot plot = architectureManager.getOrPlanActivePlot(level, colony, ledger);
            if (plot != null && !plot.completed) {
                BlockPos stand = plot.workStandSpot();
                BlockPos safeStand = new BlockPos(stand.getX(), BoryaTerrain.findSafeDryGroundY(level, stand.getX(), stand.getZ()), stand.getZ());
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_BUILDING,
                        "Іду на будівельний майданчик",
                        "Час будувати «" + plot.type.displayNameUk + "» (" + plot.nextStepIdx + "/" + plot.steps.size() + ")!",
                        safeStand, serverTick);
                return safeStand;
            }
        }

        // I. Patrol / roam colony streets cleanly
        for (int attempt = 0; attempt < 16; attempt++) {
            double angle = rng.nextDouble() * Math.PI * 2.0;
            double radius = rng.nextDouble(4.0, 26.0);
            int tx = (int) Math.round(centerX + Math.cos(angle) * radius);
            int tz = (int) Math.round(centerZ + Math.sin(angle) * radius);
            tx = Math.max(bot.getBlockX() - 36, Math.min(bot.getBlockX() + 36, tx));
            tz = Math.max(bot.getBlockZ() - 36, Math.min(bot.getBlockZ() + 36, tz));
            int ty = BoryaTerrain.findSafeDryGroundY(level, tx, tz);
            BlockPos cand = new BlockPos(tx, ty, tz);
            if (!BoryaTerrain.wet(level, cand) && !BoryaTerrain.wet(level, cand.below())
                    && BoryaTerrain.standable(level, cand, BoryaTerrain.PLAYER_HEIGHT)) {
                thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_IDLE,
                        prof == UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD
                                ? "Патрулюю межі " + colonyName : "Прогулююся околицями",
                        prof == UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD
                                ? "Оглядаю периметр колонії — чи не крадеться хтось уночі?"
                                : "Перевіряю, як росте наше поселення " + colonyName + ".",
                        cand, serverTick);
                return cand;
            }
        }

        int fx = centerX + rng.nextInt(-5, 6);
        int fz = centerZ + rng.nextInt(-5, 6);
        BlockPos fallback = new BlockPos(fx, BoryaTerrain.findSafeDryGroundY(level, fx, fz), fz);
        thoughtRecorder.record(agentId, CitizenThoughtRecorder.INTENT_IDLE,
                "Йду до центру площі", "Вертаюся на центральну площу " + colonyName + ".", fallback, serverTick);
        return fallback;
    }

    private static BlockPos standNextTo(ServerLevel level, BlockPos station) {
        int[][] adj = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, -1}};
        for (int[] d : adj) {
            BlockPos p = station.offset(d[0], 0, d[1]);
            if (BoryaTerrain.standable(level, p, BoryaTerrain.PLAYER_HEIGHT)) {
                return p;
            }
            if (BoryaTerrain.standable(level, p.below(), BoryaTerrain.PLAYER_HEIGHT)) {
                return p.below();
            }
        }
        return station;
    }

    private LivingEntity scanLocalThreat(
            ChronicleBotEntity bot,
            int agentId,
            UrbanEconomyAndProfessionsEngine.ProfessionType prof,
            KingdomGeopoliticsEngine.KingdomState myColony
    ) {
        boolean armed = hasCraftedWeapon(bot);
        double scanRange = (prof == UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD
                || prof == UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD)
                ? (armed ? 20.0 : 9.0)
                : (socialSoA.bravery[agentId] > 0.78f && armed ? 12.0 : 6.0);

        var monsters = bot.serverLevel().getEntitiesOfClass(
                Monster.class, bot.getBoundingBox().inflate(scanRange), LivingEntity::isAlive);
        LivingEntity nearest = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Monster m : monsters) {
            double d2 = bot.distanceToSqr(m);
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                nearest = m;
            }
        }
        if (nearest != null) return nearest;

        if (myColony != null && myColony.atWarWithKingdomId != -1) {
            var rivals = bot.serverLevel().getEntitiesOfClass(
                    ChronicleBotEntity.class, bot.getBoundingBox().inflate(24.0),
                    other -> other != bot && other.isAlive() && soa.kingdomId[other.getAgentId()] == myColony.atWarWithKingdomId);
            if (!rivals.isEmpty()) return rivals.getFirst();
        }
        return null;
    }

    private static void selectBestWeaponInInventory(ChronicleBotEntity bot) {
        var inv = bot.getInventory();
        for (int i = 0; i < 9; i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(Items.MACE) || s.is(Items.IRON_SWORD) || s.is(Items.STONE_SWORD)
                    || s.is(Items.WOODEN_SWORD) || s.is(Items.STONE_AXE) || s.is(Items.WOODEN_AXE)) {
                inv.selected = i;
                return;
            }
        }
    }

    private static boolean hasMaceInHotbar(ChronicleBotEntity bot) {
        var inv = bot.getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).is(Items.MACE)) return true;
        }
        return false;
    }

    private static boolean hasCraftedWeapon(ChronicleBotEntity bot) {
        return BoryaCraftingAndStationEngine.hasItem(bot, Items.WOODEN_SWORD)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.STONE_SWORD)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.IRON_SWORD)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.WOODEN_AXE)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.STONE_AXE)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.IRON_AXE)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.MACE);
    }

    private static boolean hasAnyPickaxe(ChronicleBotEntity bot) {
        return BoryaCraftingAndStationEngine.hasItem(bot, Items.WOODEN_PICKAXE)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.STONE_PICKAXE)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.IRON_PICKAXE);
    }

    private static boolean hasAnyHoe(ChronicleBotEntity bot) {
        return BoryaCraftingAndStationEngine.hasItem(bot, Items.WOODEN_HOE)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.STONE_HOE)
                || BoryaCraftingAndStationEngine.hasItem(bot, Items.IRON_HOE);
    }
}
