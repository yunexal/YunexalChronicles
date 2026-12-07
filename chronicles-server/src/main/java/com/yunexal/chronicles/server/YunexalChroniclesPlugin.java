package com.yunexal.chronicles.server;

import com.yunexal.chronicles.protocol.NodeHeartbeatPayload;
import com.yunexal.chronicles.server.airborne.AirborneFlightSoA;
import com.yunexal.chronicles.server.airborne.ElytraPidAutopilot;
import com.yunexal.chronicles.server.airborne.OrbitalMaceCombatFSM;
import com.yunexal.chronicles.server.building.SettlementArchitectureManager;
import com.yunexal.chronicles.server.cognition.BoundedSocialAndPersonalitySoA;
import com.yunexal.chronicles.server.cognition.CitizenThoughtRecorder;
import com.yunexal.chronicles.server.cognition.UtilityAiAndGoapEngine;
import com.yunexal.chronicles.server.demographics.DemographicsAndPermadeathEngine;
import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.economy.UrbanWorldMaterializerAndJustice;
import com.yunexal.chronicles.server.geopolitics.KingdomGeopoliticsEngine;
import com.yunexal.chronicles.server.lifecycle.GracefulShutdownCoordinator;
import com.yunexal.chronicles.server.lod.LazyChunkCatchUpMaterializer;
import com.yunexal.chronicles.server.lod.ThreeTierLodOrchestrator;
import com.yunexal.chronicles.server.lod.Tier0CitizenAutonomousBrain;
import com.yunexal.chronicles.server.navigation.BaritoneServerPathfinder;
import com.yunexal.chronicles.server.navigation.BoryaTerrain;
import com.yunexal.chronicles.server.network.ChronicleRedisBus;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import com.yunexal.chronicles.server.nms.Tier0EntityPoolManager;
import com.yunexal.chronicles.server.persistence.PostgresBatchFlusher;
import com.yunexal.chronicles.server.psyop.ChronicleVisualInspector;
import com.yunexal.chronicles.server.psyop.CitizenDossierCommand;
import com.yunexal.chronicles.server.psyop.TavernPsyopBriberyMenu;
import com.yunexal.chronicles.server.rumors.AgentKnowledgeSoA;
import com.yunexal.chronicles.server.rumors.AgentKnowledgeView;
import com.yunexal.chronicles.server.rumors.GlobalRumorInternTable;
import com.yunexal.chronicles.server.rumors.NamedRelicManager;
import com.yunexal.chronicles.server.rumors.PhysicalCourierManager;
import com.yunexal.chronicles.server.rumors.RumorDiffusionAndDistortionEngine;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import com.yunexal.chronicles.server.soa.InternedNameDictionary;
import com.yunexal.chronicles.server.spatial.SpatialHashGrid2D;
import com.yunexal.chronicles.server.telemetry.ChronicleHttpTelemetryServer;
import com.yunexal.chronicles.server.turing.TuringMicroBehaviorController;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Yunexal Chronicles (kingdoms-1) Master Orchestrator Plugin for Purpur 1.21.4.
 * Wires all 10 Architectural Phases into a deterministic, 20-TPS Data-Oriented Living Continent.
 */
public final class YunexalChroniclesPlugin extends JavaPlugin implements Listener {
    private AgentSoARegistry soaRegistry;
    private InternedNameDictionary nameDictionary;
    private SpatialHashGrid2D spatialGrid;
    private BoundedSocialAndPersonalitySoA socialSoA;
    private UtilityAiAndGoapEngine utilityAndGoapEngine;
    private UrbanEconomyAndProfessionsEngine economyEngine;
    private UrbanWorldMaterializerAndJustice worldJustice;
    private DemographicsAndPermadeathEngine demographicsEngine;

    private GlobalRumorInternTable rumorTable;
    private AgentKnowledgeSoA knowledgeSoA;
    private AgentKnowledgeView subjectiveKnowledgeView;
    private RumorDiffusionAndDistortionEngine rumorEngine;
    private PhysicalCourierManager courierManager;
    private NamedRelicManager relicManager;

    private KingdomGeopoliticsEngine geopoliticsEngine;
    private Tier0EntityPoolManager tier0Pool;
    private BaritoneServerPathfinder pathfinder;
    private TuringMicroBehaviorController turingMicro;
    private AirborneFlightSoA flightSoA;
    private ElytraPidAutopilot elytraAutopilot;
    private OrbitalMaceCombatFSM maceCombatFsm;

    private LazyChunkCatchUpMaterializer catchUpMaterializer;
    private ThreeTierLodOrchestrator lodOrchestrator;
    private SettlementArchitectureManager architectureManager;
    private CitizenThoughtRecorder thoughtRecorder;
    private ChronicleVisualInspector visualInspector;
    private TavernPsyopBriberyMenu psyopMenu;

    private PostgresBatchFlusher dbFlusher;
    private ChronicleRedisBus redisBus;
    private ChronicleHttpTelemetryServer httpTelemetry;
    private GracefulShutdownCoordinator shutdownCoordinator;

    private long serverTick = 0L;
    private short currentGameDay = 1;
    private volatile double rollingMspt = 5.0;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        // 1. Initialize SoA & Cognitive Core
        this.soaRegistry = new AgentSoARegistry();
        this.nameDictionary = new InternedNameDictionary();
        this.spatialGrid = new SpatialHashGrid2D(soaRegistry);
        this.socialSoA = new BoundedSocialAndPersonalitySoA();
        this.utilityAndGoapEngine = new UtilityAiAndGoapEngine();
        this.economyEngine = new UrbanEconomyAndProfessionsEngine();
        this.worldJustice = new UrbanWorldMaterializerAndJustice(economyEngine);
        this.demographicsEngine = new DemographicsAndPermadeathEngine();

        // 2. Initialize Zero-Omniscience Rumor, Courier & Relic Systems
        this.rumorTable = new GlobalRumorInternTable();
        this.knowledgeSoA = new AgentKnowledgeSoA();
        this.subjectiveKnowledgeView = new AgentKnowledgeView(rumorTable, knowledgeSoA);
        this.rumorEngine = new RumorDiffusionAndDistortionEngine(rumorTable, knowledgeSoA, socialSoA);
        this.courierManager = new PhysicalCourierManager();
        this.relicManager = new NamedRelicManager();

        // 3. Initialize Geopolitics, NMS Tier-0 Pool, Navigation, Airborne & LOD
        this.geopoliticsEngine = new KingdomGeopoliticsEngine();
        this.tier0Pool = new Tier0EntityPoolManager(soaRegistry, nameDictionary, demographicsEngine);
        this.pathfinder = new BaritoneServerPathfinder();
        this.turingMicro = new TuringMicroBehaviorController();
        this.flightSoA = new AirborneFlightSoA();
        this.elytraAutopilot = new ElytraPidAutopilot(flightSoA);
        this.maceCombatFsm = new OrbitalMaceCombatFSM(flightSoA, elytraAutopilot);
        this.catchUpMaterializer = new LazyChunkCatchUpMaterializer(economyEngine);
        this.lodOrchestrator = new ThreeTierLodOrchestrator(
                soaRegistry, spatialGrid, tier0Pool, socialSoA,
                utilityAndGoapEngine, economyEngine, rumorEngine, geopoliticsEngine, catchUpMaterializer
        );
        this.shutdownCoordinator = new GracefulShutdownCoordinator(getLogger());

        // 4. Connect PostgreSQL 17 & Hydrate Living Citizens (with Crash-Recovery Fence check)
        String jdbcUrl = System.getenv().getOrDefault("CHRONICLES_PG_URL",
                getConfig().getString("postgres.jdbc-url", "jdbc:postgresql://127.0.0.1:5432/chronicles"));
        String dbUser = System.getenv().getOrDefault("CHRONICLES_PG_USER",
                getConfig().getString("postgres.username", "chronicles"));
        String dbPass = System.getenv().getOrDefault("CHRONICLES_PG_PASSWORD",
                getConfig().getString("postgres.password", "CHANGE_ME_DB_PASSWORD"));
        this.dbFlusher = new PostgresBatchFlusher(getLogger(), "kingdoms-1", jdbcUrl, dbUser, dbPass);
        try {
            dbFlusher.initializeSchema();
            World mainWorld = Bukkit.getWorlds().getFirst();
            boolean prevClean = dbFlusher.checkAndMarkBootStart(mainWorld.getSeed());
            int hydrated = dbFlusher.loadLivingAgentsOnBoot(soaRegistry, !prevClean);
            int hydratedKingdoms = geopoliticsEngine.loadKingdomsOnBoot(dbFlusher, soaRegistry, economyEngine);
            rebalanceUniformKingdomProfessions();
            spatialGrid.rebuildAndSwap();
            getLogger().info("[YunexalChronicles] Boot hydration complete: " + hydrated
                    + " living citizens and " + hydratedKingdoms
                    + " kingdoms restored from PostgreSQL (prevCleanShutdown=" + prevClean + ").");

            // Seed WorldBox-style empty-handed pioneer colonies if fresh world
            if (soaRegistry.getActiveCount() < DemographicsAndPermadeathEngine.MIN_WORLD_BOTS || hydratedKingdoms == 0) {
                int defaultBots = getConfig().getInt("simulation.initial-seed-bots", 960);
                int defaultColonies = getConfig().getInt("simulation.initial-seed-kingdoms", 80);
                int seeded = seedContinentalCivilization(defaultColonies, defaultBots);
                if (hydratedKingdoms == 0 && hydrated > 0) {
                    var kList = new java.util.ArrayList<>(geopoliticsEngine.getAllKingdoms().values());
                    for (int i = 0; i < AgentSoARegistry.MAX_WORLD_BOTS; i++) {
                        if (soaRegistry.aliveFlags[i] == AgentSoARegistry.ALIVE_ACTIVE) {
                            var home = kList.get(i % kList.size());
                            soaRegistry.kingdomId[i] = home.kingdomId;
                            home.populationCount++;
                            if (home.rulerAgentId == AgentSoARegistry.NULL_AGENT) home.rulerAgentId = i;
                        }
                    }
                }
                getLogger().info("[YunexalChronicles] Continent ready with "
                        + geopoliticsEngine.getAllKingdoms().size() + " procedural kingdoms and "
                        + soaRegistry.getActiveCount() + " living citizens (+" + seeded + " new)!");
            }
        } catch (Exception e) {
            getLogger().severe("[YunexalChronicles] PostgreSQL initialization error: " + e.getMessage());
        }

        // 5. Connect Redis Pub/Sub Bridge to Velocity & Hub1
        String redisHost = System.getenv().getOrDefault("CHRONICLES_REDIS_HOST",
                getConfig().getString("redis.host", "127.0.0.1"));
        int redisPort = getConfig().getInt("redis.port", 6379);
        String redisPass = System.getenv().getOrDefault("CHRONICLES_REDIS_PASSWORD",
                getConfig().getString("redis.password", "CHANGE_ME_REDIS_PASSWORD"));
        this.redisBus = new ChronicleRedisBus(getLogger());
        this.redisBus.connect(redisHost, redisPort, redisPass);

        // 6. Start Read-Only HTTP/JSON Telemetry Server (:8095)
        int httpPort = getConfig().getInt("telemetry.http-port", 8095);
        this.httpTelemetry = new ChronicleHttpTelemetryServer(getLogger(), this);
        this.httpTelemetry.start("0.0.0.0", httpPort);

        this.architectureManager = new SettlementArchitectureManager();
        this.thoughtRecorder = new CitizenThoughtRecorder();
        Tier0CitizenAutonomousBrain tier0Brain = new Tier0CitizenAutonomousBrain(
                soaRegistry, nameDictionary, socialSoA, utilityAndGoapEngine,
                economyEngine, worldJustice, geopoliticsEngine, pathfinder,
                architectureManager, thoughtRecorder,
                turingMicro, flightSoA, elytraAutopilot, maceCombatFsm,
                relicManager, rumorTable, knowledgeSoA, redisBus, dbFlusher
        );
        this.lodOrchestrator.setTier0Brain(tier0Brain);
        this.lodOrchestrator.setDemographicsEngine(demographicsEngine);

        // 7. Register Listeners, Commands & Main 20-TPS Simulation Loop
        this.visualInspector = new ChronicleVisualInspector(this);
        this.psyopMenu = new TavernPsyopBriberyMenu(
                soaRegistry, spatialGrid, socialSoA, rumorTable, knowledgeSoA, () -> currentGameDay);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getPluginManager().registerEvents(psyopMenu, this);
        Bukkit.getPluginManager().registerEvents(visualInspector, this);

        var visionCmd = Objects.requireNonNull(getCommand("vision"));
        visionCmd.setExecutor(visualInspector);
        visionCmd.setTabCompleter(visualInspector);

        CitizenDossierCommand cmdExecutor = new CitizenDossierCommand(this);
        Objects.requireNonNull(getCommand("dossier")).setExecutor(cmdExecutor);
        Objects.requireNonNull(getCommand("psyop")).setExecutor(cmdExecutor);
        Objects.requireNonNull(getCommand("chronicles-admin")).setExecutor(cmdExecutor);

        Bukkit.getScheduler().runTaskTimer(this, this::tickContinentMainLoop, 1L, 1L);
    }

    private void tickContinentMainLoop() {
        long tickStartNs = System.nanoTime();
        serverTick++;

        MinecraftServer mcServer = ((CraftServer) Bukkit.getServer()).getServer();
        World bukkitWorld = Bukkit.getWorlds().getFirst();
        ServerLevel overworld = ((CraftWorld) bukkitWorld).getHandle();
        currentGameDay = (short) Math.max(1L, (overworld.getDayTime() / 24_000L) + 1L);

        // 1. Orchestrate 3-Tier LOD (Tier 0 NMS 20Hz, Tier 1 Regional, Tier 2 Macro 20k sweep, Acoustic Gossip)
        lodOrchestrator.tickOrchestrator(mcServer, overworld, serverTick, currentGameDay, rollingMspt);

        // 2. Drain budgeted LazyChunkCatchUpMaterializer (<= 1.2ms/tick) & client-side Visual Inspector (/vision)
        catchUpMaterializer.drainBudgetedOnMainThread(overworld);
        if (visualInspector != null) {
            visualInspector.tickVisuals(overworld, serverTick);
        }

        // 3. Macro Geopolitics & Casus Belli check every 100 ticks (5s)
        if (serverTick % 100L == 0L) {
            geopoliticsEngine.tickMacroGeopolitics(
                    soaRegistry, subjectiveKnowledgeView, economyEngine, redisBus, dbFlusher, overworld, currentGameDay);
        }

        // 4. Publish live Heartbeat to Velocity & Hub1 every 40 ticks (2s)
        if (serverTick % 40L == 0L) {
            redisBus.publishHeartbeat(new NodeHeartbeatPayload(
                    "kingdoms-1",
                    System.currentTimeMillis(),
                    getHumanOnlineCount(),
                    Bukkit.getMaxPlayers(),
                    soaRegistry.getActiveCount(),
                    tier0Pool.getMaterializedCount(),
                    lodOrchestrator.getTier1CountEstimate(),
                    lodOrchestrator.getTier2CountEstimate(),
                    geopoliticsEngine.getAllKingdoms().size(),
                    geopoliticsEngine.getActiveWarsCount(),
                    rollingMspt,
                    getRecentTps(),
                    true
            ));
        }

        // 5. Trigger asynchronous batched PostgreSQL UNNEST delta flush every 200 ticks (10s)
        if (serverTick % 200L == 0L) {
            dbFlusher.triggerAsyncDirtyFlush(soaRegistry, serverTick, 4);
        }

        double elapsedMs = (System.nanoTime() - tickStartNs) / 1_000_000.0;
        double serverMspt = Bukkit.getAverageTickTime();
        rollingMspt = Math.max(elapsedMs, serverMspt);
    }

    /**
     * Seeds procedural sovereign kingdoms, pioneer communes, and bandit camps strictly on VERIFIED DRY LAND
     * (ported from Borya Surface.fromMap() via ChunkGenerator.getFirstFreeHeight — zero ocean spawns!)
     * with Kingdom #1 anchored right at the world's shared spawn point!
     */
    public synchronized int seedContinentalCivilization(int kingdomCount, int desiredTotalBots) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        KingdomGeopoliticsEngine.BiomeDoctrine[] doctrines = KingdomGeopoliticsEngine.BiomeDoctrine.values();

        ServerLevel overworld = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
        net.minecraft.core.BlockPos worldSpawn = overworld.getSharedSpawnPos();
        var chunkGen = overworld.getChunkSource().getGenerator();
        var randomState = overworld.getChunkSource().randomState();
        int seaLevel = overworld.getSeaLevel();

        // Create procedural kingdoms strictly on verified dry land (Kingdom #1 directly at world spawn!)
        int existingKingdoms = geopoliticsEngine.getAllKingdoms().size();
        for (int k = existingKingdoms; k < kingdomCount; k++) {
            int rawX;
            int rawZ;
            if (k == 0) {
                rawX = worldSpawn.getX();
                rawZ = worldSpawn.getZ();
            } else {
                double radius = 240.0 + Math.sqrt(k) * 440.0;
                double angle = k * 2.399963229728653; // Golden-angle spiral around spawn
                rawX = worldSpawn.getX() + (int) Math.round(Math.cos(angle) * radius);
                rawZ = worldSpawn.getZ() + (int) Math.round(Math.sin(angle) * radius);
            }

            // Guarantee capital sits on solid dry land (NEVER ocean or river!) without loading chunks
            int[] dry = BoryaTerrain.findDryLandCapital(overworld, rawX, rawZ, 512);
            int cx = dry[0];
            int cz = dry[2];

            // WorldBox-style start: ALL settlements begin as small Pioneer Colonies (ZERO pre-formed kingdoms!)
            KingdomGeopoliticsEngine.GovernmentType gov = KingdomGeopoliticsEngine.GovernmentType.PIONEER_COMMUNE;
            KingdomGeopoliticsEngine.BiomeDoctrine doc = doctrines[k % doctrines.length];
            geopoliticsEngine.foundProceduralKingdom(gov, doc, cx, cz, economyEngine, dbFlusher, currentGameDay);
        }

        var kingdomList = new java.util.ArrayList<>(geopoliticsEngine.getAllKingdoms().values());
        if (kingdomList.isEmpty()) {
            return 0;
        }

        // Precompute verified dry-land spawn pads per kingdom (fast O(K) noise sampling instead of 20k*6!)
        int[][][] dryPadsByKingdom = new int[kingdomList.size()][][];
        for (int ki = 0; ki < kingdomList.size(); ki++) {
            KingdomGeopoliticsEngine.KingdomState ks = kingdomList.get(ki);
            java.util.List<int[]> pads = new java.util.ArrayList<>(9);
            int capY = Math.max(seaLevel + 2, chunkGen.getFirstFreeHeight(ks.capitalX, ks.capitalZ,
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, overworld, randomState));
            pads.add(new int[]{ks.capitalX, capY, ks.capitalZ});
            for (int ox = -18; ox <= 18; ox += 18) {
                for (int oz = -18; oz <= 18; oz += 18) {
                    if (ox == 0 && oz == 0) continue;
                    int px = ks.capitalX + ox;
                    int pz = ks.capitalZ + oz;
                    int py = chunkGen.getFirstFreeHeight(px, pz,
                            net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, overworld, randomState);
                    if (py > seaLevel + 1) {
                        pads.add(new int[]{px, py, pz});
                    }
                }
            }
            dryPadsByKingdom[ki] = pads.toArray(new int[0][]);
        }

        int spawned = 0;

        while (soaRegistry.getActiveCount() < desiredTotalBots && soaRegistry.getActiveCount() < AgentSoARegistry.MAX_WORLD_BOTS) {
            int kIdx = spawned % kingdomList.size();
            KingdomGeopoliticsEngine.KingdomState home = kingdomList.get(kIdx);
            UUID uuid = soaRegistry.mintBotUuid();
            int id = soaRegistry.allocateAgent(uuid);
            if (id == AgentSoARegistry.NULL_AGENT) {
                break;
            }

            int[][] pads = dryPadsByKingdom[kIdx];
            int[] pad = pads[rng.nextInt(pads.length)];
            double sx = pad[0] + rng.nextDouble(-4.5, 4.5);
            double sy = pad[1];
            double sz = pad[2] + rng.nextDouble(-4.5, 4.5);

            soaRegistry.firstNameId[id] = rng.nextInt(nameDictionary.firstNamePoolSize());
            soaRegistry.dynastyNameId[id] = rng.nextInt(nameDictionary.dynastyPoolSize());
            soaRegistry.skinVariantId[id] = (short) rng.nextInt(64);
            soaRegistry.kingdomId[id] = home.kingdomId;
            soaRegistry.settlementId[id] = home.kingdomId;
            soaRegistry.professionId[id] = pickBalancedProfessionId(id, home.kingdomId);
            soaRegistry.birthGameDay[id] = (short) (currentGameDay - rng.nextInt(18, 52));
            soaRegistry.posX[id] = sx;
            soaRegistry.posY[id] = sy;
            soaRegistry.posZ[id] = sz;
            soaRegistry.yaw[id] = rng.nextFloat() * 360.0f - 180.0f;

            socialSoA.randomizeAdultTraits(id, rng);
            flightSoA.flightSkill[id] = (byte) (soaRegistry.professionId[id] == UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD.ordinal()
                    ? rng.nextInt(10, 95) : rng.nextInt(0, 25));

            if (home.rulerAgentId == AgentSoARegistry.NULL_AGENT) {
                home.rulerAgentId = id;
            }
            home.populationCount++;

            // Seed initial local rumor so acoustic Telephone-Game diffusion starts immediately!
            if (id % 25 == 0) {
                int rId = rumorTable.mintObjectiveRumor(
                        GlobalRumorInternTable.RumorTopic.ORE_VEIN_DISCOVERY,
                        home.kingdomId, id, home.capitalX + 120, home.capitalZ - 90, 60, currentGameDay
                );
                knowledgeSoA.learnRumor(id, rId, 90, currentGameDay);
            }
            spawned++;
        }

        spatialGrid.rebuildAndSwap();
        dbFlusher.triggerAsyncDirtyFlush(soaRegistry, serverTick, 16);
        return spawned;
    }

    private void rebalanceUniformKingdomProfessions() {
        // Fix any legacy kingdom whose citizens all ended up with a single identical profession (gcd(180, 12) = 12)
        it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap distinctMaskByKingdom = new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        for (int id = 0; id < AgentSoARegistry.MAX_WORLD_BOTS; id++) {
            if (soaRegistry.aliveFlags[id] == AgentSoARegistry.ALIVE_ACTIVE) {
                int k = soaRegistry.kingdomId[id];
                distinctMaskByKingdom.put(k, distinctMaskByKingdom.get(k) | (1 << (soaRegistry.professionId[id] & 15)));
            }
        }
        int fixed = 0;
        for (int id = 0; id < AgentSoARegistry.MAX_WORLD_BOTS; id++) {
            if (soaRegistry.aliveFlags[id] == AgentSoARegistry.ALIVE_ACTIVE) {
                int k = soaRegistry.kingdomId[id];
                if (Integer.bitCount(distinctMaskByKingdom.get(k)) <= 2) {
                    soaRegistry.professionId[id] = pickBalancedProfessionId(id, k);
                    if (soaRegistry.professionId[id] == UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD.ordinal()) {
                        flightSoA.flightSkill[id] = (byte) ThreadLocalRandom.current().nextInt(35, 95);
                    }
                    soaRegistry.markDirty(id);
                    fixed++;
                }
            }
        }
        if (fixed > 0) {
            getLogger().info("[YunexalChronicles] Rebalanced diverse professions across " + fixed + " citizens!");
        }
    }

    private static byte pickBalancedProfessionId(int agentId, int kingdomId) {
        // Golden-ratio mix breaks any modulo correlation with kingdom count
        int h = Math.floorMod((agentId * 37) ^ (kingdomId * 131) ^ (agentId / 12), 100);
        if (h < 18) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.GUARD.ordinal();
        if (h < 28) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.AIRBORNE_GUARD.ordinal();
        if (h < 42) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.BUILDER.ordinal();
        if (h < 56) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.FARMER.ordinal();
        if (h < 68) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.LUMBERJACK.ordinal();
        if (h < 78) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.MINER.ordinal();
        if (h < 84) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.BLACKSMITH.ordinal();
        if (h < 89) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.SMELTER.ordinal();
        if (h < 93) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.ALCHEMIST_TAVERNKEEPER.ordinal();
        if (h < 97) return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.COURIER.ordinal();
        return (byte) UrbanEconomyAndProfessionsEngine.ProfessionType.ARCHITECT.ordinal();
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        ServerPlayer nmsHuman = ((CraftPlayer) event.getPlayer()).getHandle();
        if (!(nmsHuman instanceof ChronicleBotEntity)) {
            tier0Pool.sendAllActiveBotProfilesToJoiningHuman(nmsHuman);
        }
    }

    @EventHandler
    public void onBlockPlace(BlockPlaceEvent event) {
        var b = event.getBlockPlaced();
        economyEngine.markArtificialBlock(b.getX(), b.getY(), b.getZ());
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        catchUpMaterializer.onChunkLoaded(event.getChunk().getX(), event.getChunk().getZ());
    }

    @Override
    public void onDisable() {
        MinecraftServer mcServer = ((CraftServer) Bukkit.getServer()).getServer();
        shutdownCoordinator.executeTransactionalShutdown(
                mcServer,
                soaRegistry,
                tier0Pool,
                flightSoA,
                maceCombatFsm,
                pathfinder,
                redisBus,
                dbFlusher,
                httpTelemetry,
                serverTick,
                currentGameDay
        );
    }

    public int getHumanOnlineCount() {
        int humans = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!(((CraftPlayer) p).getHandle() instanceof ChronicleBotEntity)) {
                humans++;
            }
        }
        return humans;
    }

    public double getRecentTps() {
        double[] tps = Bukkit.getTPS();
        return tps.length > 0 ? Math.min(20.0, tps[0]) : 20.0;
    }

    public double getRollingMspt() {
        return rollingMspt;
    }

    public long getServerTick() {
        return serverTick;
    }

    public short getCurrentGameDay() {
        return currentGameDay;
    }

    public AgentSoARegistry getSoaRegistry() {
        return soaRegistry;
    }

    public InternedNameDictionary getNameDictionary() {
        return nameDictionary;
    }

    public SpatialHashGrid2D getSpatialGrid() {
        return spatialGrid;
    }

    public BoundedSocialAndPersonalitySoA getSocialSoA() {
        return socialSoA;
    }

    public DemographicsAndPermadeathEngine getDemographicsEngine() {
        return demographicsEngine;
    }

    public GlobalRumorInternTable getRumorTable() {
        return rumorTable;
    }

    public AgentKnowledgeSoA getKnowledgeSoA() {
        return knowledgeSoA;
    }

    public NamedRelicManager getRelicManager() {
        return relicManager;
    }

    public KingdomGeopoliticsEngine getGeopoliticsEngine() {
        return geopoliticsEngine;
    }

    public Tier0EntityPoolManager getTier0Pool() {
        return tier0Pool;
    }

    public ThreeTierLodOrchestrator getLodOrchestrator() {
        return lodOrchestrator;
    }

    public UrbanEconomyAndProfessionsEngine getEconomyEngine() {
        return economyEngine;
    }

    public SettlementArchitectureManager getArchitectureManager() {
        return architectureManager;
    }

    public CitizenThoughtRecorder getThoughtRecorder() {
        return thoughtRecorder;
    }

    public ChronicleVisualInspector getVisualInspector() {
        return visualInspector;
    }

    public TavernPsyopBriberyMenu getPsyopMenu() {
        return psyopMenu;
    }

    public PostgresBatchFlusher getDbFlusher() {
        return dbFlusher;
    }
}
