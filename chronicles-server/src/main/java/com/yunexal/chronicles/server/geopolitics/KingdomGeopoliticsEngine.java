package com.yunexal.chronicles.server.geopolitics;

import com.yunexal.chronicles.protocol.MilestoneCategory;
import com.yunexal.chronicles.protocol.WorldMilestoneEvent;
import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.network.ChronicleRedisBus;
import com.yunexal.chronicles.server.persistence.PostgresBatchFlusher;
import com.yunexal.chronicles.server.rumors.AgentKnowledgeView;
import com.yunexal.chronicles.server.rumors.GlobalRumorInternTable;
import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.horse.Mule;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BannerPattern;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BannerPatterns;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Procedural Kingdoms, Biome Cultural Doctrines, Heraldry, Physical Trade Caravans & Warfare (Phase 9):
 *  - Supports 150-300+ autonomous sovereign kingdoms, vassals, and bandit camps across a 16x16 km continent,
 *  - Pioneer "Exodus" fission when settlements approach MAX_KINGDOM_SIZE (120),
 *  - Bandit Camp -> Military Junta sedentarization when accumulated loot >= 600,
 *  - 6-layer procedural BannerPatternLayers heraldry stamped onto town banners & guard shields,
 *  - Physical Mule TradeCaravans hauling surplus goods between allied markets,
 *  - Strictly non-omniscient Casus Belli War FSM evaluated via ruler's subjective AgentKnowledgeView!
 */
public final class KingdomGeopoliticsEngine {
    public enum GovernmentType {
        PIONEER_COMMUNE,
        FEUDAL_MONARCHY,
        MERCHANT_REPUBLIC,
        BANDIT_CAMP,
        MILITARY_JUNTA
    }

    public enum BiomeDoctrine {
        MOUNTAIN_CITADEL, // Heavy stone fortifications, iron/mace focus, airborne division
        PLAINS_AGRARIAN,  // Breadbasket cavalry & trade caravans
        DESERT_BAZAAR,    // Gold/glass/potion mercantile guilds
        TAIGA_TIMBER_CLAN // Timber forts, archers, resilient rangers
    }

    public enum CasusBelli {
        NONE,
        BORDER_FRICTION,
        CARAVAN_RAID_RETALIATION,
        BLOOD_FEUD_REGICIDE,
        RELIC_CRUSADE
    }

    public static final class KingdomState {
        public final int kingdomId;
        public String nameUk;
        public GovernmentType governmentType;
        public BiomeDoctrine doctrine;
        public int capitalX;
        public int capitalZ;
        public int rulerAgentId = AgentSoARegistry.NULL_AGENT;
        public int suzerainKingdomId = -1; // >= 0 when vassalized
        public int treasuryGold;
        public int banditLootStash;
        public int populationCount;
        public final DyeColor primaryColor;
        public final DyeColor secondaryColor;
        public final short heraldrySeed;
        public int atWarWithKingdomId = -1;
        public CasusBelli activeCasusBelli = CasusBelli.NONE;

        public KingdomState(
                int kingdomId,
                String nameUk,
                GovernmentType governmentType,
                BiomeDoctrine doctrine,
                int capitalX,
                int capitalZ,
                DyeColor primaryColor,
                DyeColor secondaryColor,
                short heraldrySeed
        ) {
            this.kingdomId = kingdomId;
            this.nameUk = nameUk;
            this.governmentType = governmentType;
            this.doctrine = doctrine;
            this.capitalX = capitalX;
            this.capitalZ = capitalZ;
            this.primaryColor = primaryColor;
            this.secondaryColor = secondaryColor;
            this.heraldrySeed = heraldrySeed;
            this.treasuryGold = (governmentType == GovernmentType.PIONEER_COMMUNE) ? 0 : 250;
        }

        public boolean isAscendedKingdom() {
            return governmentType != GovernmentType.PIONEER_COMMUNE && governmentType != GovernmentType.BANDIT_CAMP;
        }
    }

    public record TradeCaravan(
            int caravanId,
            int originKingdomId,
            int destKingdomId,
            int leadMerchantAgentId,
            double currentX,
            double currentZ,
            int carriedFoodUnits,
            int carriedIronIngots,
            int goldValue
    ) {}

    private static final String[] KINGDOM_PREFIXES_UK = {
            "Королівство", "Князівство", "Вільна Марка", "Цитадель", "Республіка", "Орден", "Бастіон", "Домініон"
    };
    private static final String[] KINGDOM_ROOTS_UK = {
            "Залізного Хребта", "Золотої Долини", "Срібних Вітрів", "Чорного Граніту", "Північної Зорі",
            "Янтарного Берега", "Скелястого Грому", "Багряного Щита", "Соколиного Піку", "Тихої Гавані",
            "Воронячого Лісу", "Кришталевої Вежі", "Глибокої Рудні", "Смарагдового Лугу", "Буревісника",
            "Древнього Дуба", "Піщаних Воріт", "Холодного Горна", "Зоряного Купола", "Сірого Каменю"
    };

    @SuppressWarnings("unchecked")
    private static final ResourceKey<BannerPattern>[] HERALDRY_PATTERNS = new ResourceKey[] {
            BannerPatterns.STRIPE_CENTER,
            BannerPatterns.CROSS,
            BannerPatterns.STRAIGHT_CROSS,
            BannerPatterns.CIRCLE_MIDDLE,
            BannerPatterns.BORDER,
            BannerPatterns.CURLY_BORDER,
            BannerPatterns.GRADIENT,
            BannerPatterns.SKULL,
            BannerPatterns.STRIPE_DOWNRIGHT,
            BannerPatterns.STRIPE_BOTTOM
    };

    private final Int2ObjectOpenHashMap<KingdomState> kingdoms = new Int2ObjectOpenHashMap<>(320);
    private final Long2ByteOpenHashMap diplomaticStanding = new Long2ByteOpenHashMap(4096); // packed pair -> -100..+100
    private final Int2ObjectOpenHashMap<TradeCaravan> activeCaravans = new Int2ObjectOpenHashMap<>(128);
    private int nextKingdomId = 1;
    private int nextCaravanId = 1;

    public KingdomState foundProceduralKingdom(
            GovernmentType gov,
            BiomeDoctrine doctrine,
            int capitalX,
            int capitalZ,
            UrbanEconomyAndProfessionsEngine economy,
            PostgresBatchFlusher dbFlusher,
            short currentGameDay
    ) {
        int id = nextKingdomId++;
        DyeColor[] colors = DyeColor.values();
        DyeColor primary = colors[Math.floorMod(id * 5, colors.length)];
        DyeColor secondary = colors[Math.floorMod(id * 11 + 3, colors.length)];
        String prefix = switch (gov) {
            case PIONEER_COMMUNE -> "Колонія";
            case BANDIT_CAMP -> "Табір Розбійників";
            default -> KINGDOM_PREFIXES_UK[Math.floorMod(id, KINGDOM_PREFIXES_UK.length)];
        };
        String root = KINGDOM_ROOTS_UK[Math.floorMod(id * 7, KINGDOM_ROOTS_UK.length)] + " " + toRoman(1 + (id / KINGDOM_ROOTS_UK.length));
        String fullName = prefix + " " + root;

        KingdomState state = new KingdomState(id, fullName, gov, doctrine, capitalX, capitalZ, primary, secondary, (short) (id * 31337));
        kingdoms.put(id, state);
        economy.getOrCreateLedger(id, id, capitalX, 72, capitalZ);

        if (dbFlusher != null) {
            persistKingdomAsync(dbFlusher, state, currentGameDay);
        }
        return state;
    }

    /**
     * Stamps 6-layer procedural kingdom heraldry onto a vanilla Shield or Banner (Phase 9.4)
     * so human players visually identify factions from afar with zero client mods!
     */
    public ItemStack createHeraldicShield(RegistryAccess registryAccess, KingdomState kingdom) {
        ItemStack shield = new ItemStack(Items.SHIELD, 1);
        shield.set(DataComponents.BASE_COLOR, kingdom.primaryColor);
        shield.set(DataComponents.BANNER_PATTERNS, buildBannerLayers(registryAccess, kingdom));
        shield.set(DataComponents.CUSTOM_NAME, Component.literal("§eЩит: " + kingdom.nameUk));
        return shield;
    }

    public BannerPatternLayers buildBannerLayers(RegistryAccess registryAccess, KingdomState kingdom) {
        var lookup = registryAccess.lookupOrThrow(Registries.BANNER_PATTERN);
        List<BannerPatternLayers.Layer> layers = new ArrayList<>(6);
        int seed = Short.toUnsignedInt(kingdom.heraldrySeed);
        DyeColor[] colors = DyeColor.values();

        for (int i = 0; i < 6; i++) {
            ResourceKey<BannerPattern> key = HERALDRY_PATTERNS[Math.floorMod(seed + i * 3, HERALDRY_PATTERNS.length)];
            DyeColor layerColor = (i % 2 == 0)
                    ? kingdom.secondaryColor
                    : colors[Math.floorMod(seed + i * 7, colors.length)];
            layers.add(new BannerPatternLayers.Layer(lookup.getOrThrow(key), layerColor));
        }
        return new BannerPatternLayers(layers);
    }

    /**
     * Evaluates Pioneer Exodus fission, Bandit-to-Junta evolution, and subjective Casus Belli wars!
     * Strictly obeys Zero-Omniscience: rulers only react to beliefs inside their own AgentKnowledgeView!
     */
    public void tickMacroGeopolitics(
            AgentSoARegistry soa,
            AgentKnowledgeView subjectiveKnowledge,
            UrbanEconomyAndProfessionsEngine economy,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher,
            ServerLevel overworldOrNull,
            short currentGameDay
    ) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        for (KingdomState k : new ArrayList<>(kingdoms.values())) {
            var ledger = economy.getOrCreateLedger(k.kingdomId, k.kingdomId, k.capitalX, 72, k.capitalZ);

            // 0. WorldBox-style Organic Kingdom Founding:
            // A Pioneer Colony proclaims a sovereign Kingdom ONLY after building real shelter & smelting iron!
            if (k.governmentType == GovernmentType.PIONEER_COMMUNE) {
                if (ledger.techEra == 0 && (ledger.hasCraftingTable || ledger.stock[UrbanEconomyAndProfessionsEngine.COM_OAK_LOG] >= 24)) {
                    ledger.techEra = 1; // Wood & Stone Village era
                }
                if (k.populationCount >= 20
                        && (ledger.builtBlocks >= 40 || ledger.bedCapacity >= 20)
                        && ledger.stock[UrbanEconomyAndProfessionsEngine.COM_IRON_INGOT] >= 16) {
                    k.governmentType = (k.kingdomId % 3 == 0) ? GovernmentType.MERCHANT_REPUBLIC : GovernmentType.FEUDAL_MONARCHY;
                    ledger.techEra = 2;
                    String royalPrefix = KINGDOM_PREFIXES_UK[Math.floorMod(k.kingdomId, KINGDOM_PREFIXES_UK.length)];
                    k.nameUk = k.nameUk.replaceFirst("^Колонія", royalPrefix);
                    String crownMsg = k.nameUk + " виросло з колонії першопрохідців, виплавило залізо й проголосило суверенне королівство!";
                    if (dbFlusher != null) {
                        persistKingdomAsync(dbFlusher, k, currentGameDay);
                        dbFlusher.recordChronicleAsync(k.kingdomId, currentGameDay, 4, crownMsg, k.capitalX, k.capitalZ);
                    }
                    if (redisBus != null) {
                        redisBus.publishMilestone(new WorldMilestoneEvent(
                                java.util.UUID.randomUUID(),
                                System.currentTimeMillis(),
                                currentGameDay,
                                MilestoneCategory.EXODUS_REBELLION,
                                k.kingdomId,
                                -1,
                                "ЗАСНУВАННЯ НОВОГО КОРОЛІВСТВА",
                                crownMsg,
                                k.capitalX,
                                k.capitalZ
                        ));
                    }
                }
            }

            // 1. Bandit Camp -> Military Junta sedentarization!
            if (k.governmentType == GovernmentType.BANDIT_CAMP && k.banditLootStash >= 600) {
                k.governmentType = GovernmentType.MILITARY_JUNTA;
                k.treasuryGold += k.banditLootStash;
                k.banditLootStash = 0;
                k.nameUk = k.nameUk.replace("Табір Розбійників", "Військова Хунта");
                if (dbFlusher != null) {
                    dbFlusher.recordChronicleAsync(k.kingdomId, currentGameDay, 4,
                            k.nameUk + " накопичила величезні трофеї, звела кам'яну цитадель і проголосила суверенну державу!",
                            k.capitalX, k.capitalZ);
                }
            }

            // 2. Pioneer Exodus Fission when overcrowding > 108 citizens (cap 120)
            if (k.populationCount >= 108 && kingdoms.size() < 300 && rng.nextFloat() < 0.25f) {
                double angle = rng.nextDouble() * Math.PI * 2.0;
                int dist = rng.nextInt(450, 900);
                int nx = Math.max(-7500, Math.min(7500, k.capitalX + (int) (Math.cos(angle) * dist)));
                int nz = Math.max(-7500, Math.min(7500, k.capitalZ + (int) (Math.sin(angle) * dist)));
                if (overworldOrNull != null) {
                    int[] dry = com.yunexal.chronicles.server.navigation.BoryaTerrain.findDryLandCapital(overworldOrNull, nx, nz, 384);
                    nx = dry[0];
                    nz = dry[2];
                }
                KingdomState colony = foundProceduralKingdom(
                        GovernmentType.PIONEER_COMMUNE, k.doctrine, nx, nz, economy, dbFlusher, currentGameDay);
                setStanding(k.kingdomId, colony.kingdomId, 65);
                if (dbFlusher != null) {
                    dbFlusher.recordChronicleAsync(colony.kingdomId, currentGameDay, 3,
                            "Піонери вирушили у Великий Вихід із " + k.nameUk + " та заснували " + colony.nameUk + "!",
                            nx, nz);
                }
            }

            // 3. Subjective Casus Belli Evaluation via Ruler's AgentKnowledgeView (Zero-Omniscience!)
            if (k.rulerAgentId != AgentSoARegistry.NULL_AGENT && k.atWarWithKingdomId == -1) {
                var relicBelief = subjectiveKnowledge.findStrongestBeliefByTopic(
                        k.rulerAgentId, GlobalRumorInternTable.RumorTopic.NAMED_RELIC_SIGHTING, 65);
                if (relicBelief != null && relicBelief.blamedActorId() >= 0) {
                    int holderKingdom = soa.kingdomId[relicBelief.blamedActorId()];
                    if (holderKingdom > 0 && holderKingdom != k.kingdomId && getStanding(k.kingdomId, holderKingdom) < -25) {
                        declareWar(k, kingdoms.get(holderKingdom), CasusBelli.RELIC_CRUSADE, redisBus, dbFlusher, currentGameDay);
                        continue;
                    }
                }

                var mobBelief = subjectiveKnowledge.findStrongestBeliefByTopic(
                        k.rulerAgentId, GlobalRumorInternTable.RumorTopic.ARMY_MOBILIZATION, 60);
                if (mobBelief != null && mobBelief.subjectId() > 0 && mobBelief.subjectId() != k.kingdomId) {
                    KingdomState rival = kingdoms.get(mobBelief.subjectId());
                    if (rival != null && getStanding(k.kingdomId, rival.kingdomId) < -40) {
                        declareWar(k, rival, CasusBelli.BORDER_FRICTION, redisBus, dbFlusher, currentGameDay);
                    }
                }
            }
        }
    }

    public void declareWar(
            KingdomState aggressor,
            KingdomState defender,
            CasusBelli cb,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher,
            short currentGameDay
    ) {
        if (aggressor == null || defender == null || aggressor.kingdomId == defender.kingdomId) {
            return;
        }
        aggressor.atWarWithKingdomId = defender.kingdomId;
        aggressor.activeCasusBelli = cb;
        defender.atWarWithKingdomId = aggressor.kingdomId;
        defender.activeCasusBelli = cb;
        setStanding(aggressor.kingdomId, defender.kingdomId, -100);

        String summary = aggressor.nameUk + " оголосило війну " + defender.nameUk + " (привід: " + cb.name() + ")!";
        if (redisBus != null) {
            redisBus.publishMilestone(new WorldMilestoneEvent(
                    java.util.UUID.randomUUID(),
                    System.currentTimeMillis(),
                    currentGameDay,
                    MilestoneCategory.WORLD_WAR_DECLARED,
                    aggressor.kingdomId,
                    defender.kingdomId,
                    "КОНТИНЕНТАЛЬНА ВІЙНА",
                    summary,
                    aggressor.capitalX,
                    aggressor.capitalZ
            ));
        }
        if (dbFlusher != null) {
            dbFlusher.recordChronicleAsync(aggressor.kingdomId, currentGameDay, 5, summary, aggressor.capitalX, aggressor.capitalZ);
        }
    }

    public void vassalizeDefeatedKingdom(
            KingdomState victor,
            KingdomState defeated,
            ChronicleRedisBus redisBus,
            PostgresBatchFlusher dbFlusher,
            short currentGameDay
    ) {
        defeated.suzerainKingdomId = victor.kingdomId;
        defeated.atWarWithKingdomId = -1;
        victor.atWarWithKingdomId = -1;
        setStanding(victor.kingdomId, defeated.kingdomId, 35);

        String msg = defeated.nameUk + " капітулювало та присягнуло на васалітет перед " + victor.nameUk + "!";
        if (redisBus != null) {
            redisBus.publishMilestone(new WorldMilestoneEvent(
                    java.util.UUID.randomUUID(),
                    System.currentTimeMillis(),
                    currentGameDay,
                    MilestoneCategory.EMPIRE_COLLAPSE,
                    victor.kingdomId,
                    defeated.kingdomId,
                    "ПАДІННЯ ТА ВАСАЛІТЕТ",
                    msg,
                    defeated.capitalX,
                    defeated.capitalZ
            ));
        }
        if (dbFlusher != null) {
            dbFlusher.recordChronicleAsync(victor.kingdomId, currentGameDay, 5, msg, defeated.capitalX, defeated.capitalZ);
        }
    }

    /**
     * Dispatches a physical pack-Mule TradeCaravan between two peaceful kingdoms (Phase 9.5).
     */
    public TradeCaravan dispatchTradeCaravan(
            KingdomState origin,
            KingdomState destination,
            int merchantAgentId,
            int foodUnits,
            int ironIngots,
            ServerLevel levelOrNullForPhysicalMule
    ) {
        int id = nextCaravanId++;
        TradeCaravan caravan = new TradeCaravan(
                id, origin.kingdomId, destination.kingdomId, merchantAgentId,
                origin.capitalX, origin.capitalZ, foodUnits, ironIngots,
                foodUnits * 2 + ironIngots * 5
        );
        activeCaravans.put(id, caravan);

        if (levelOrNullForPhysicalMule != null && levelOrNullForPhysicalMule.hasChunk(origin.capitalX >> 4, origin.capitalZ >> 4)) {
            Mule packMule = new Mule(EntityType.MULE, levelOrNullForPhysicalMule);
            int y = levelOrNullForPhysicalMule.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin.capitalX, origin.capitalZ);
            packMule.moveTo(origin.capitalX + 0.5, y, origin.capitalZ + 0.5, 0.0f, 0.0f);
            packMule.setTamed(true);
            packMule.setChest(true);
            packMule.setCustomName(Component.literal("§6Караван: " + origin.nameUk + " ➔ " + destination.nameUk));
            levelOrNullForPhysicalMule.addFreshEntity(packMule);
        }
        return caravan;
    }

    public int getStanding(int kingdomA, int kingdomB) {
        if (kingdomA == kingdomB) return 100;
        long key = packPair(kingdomA, kingdomB);
        return diplomaticStanding.get(key);
    }

    public void setStanding(int kingdomA, int kingdomB, int standing) {
        if (kingdomA == kingdomB) return;
        diplomaticStanding.put(packPair(kingdomA, kingdomB), (byte) Math.max(-100, Math.min(100, standing)));
    }

    public KingdomState getKingdom(int kingdomId) {
        return kingdoms.get(kingdomId);
    }

    /**
     * Computes live territorial control radius (blocks) for a colony/kingdom based on population & architecture.
     */
    public double getTerritoryRadiusBlocks(KingdomState k, UrbanEconomyAndProfessionsEngine economy) {
        if (k == null) return 0.0;
        var ledger = economy != null ? economy.getLedger(k.kingdomId) : null;
        int built = ledger != null ? ledger.builtBlocks : 0;
        double bonus = Math.min(92.0, k.populationCount * 1.45 + built * 0.08 + (k.isAscendedKingdom() ? 18.0 : 0.0));
        return 42.0 + bonus;
    }

    /**
     * Resolves which colony/kingdom owns `(worldX, worldZ)` using weighted Voronoi clipping within territory radii.
     */
    public KingdomState findTerritoryOwnerAt(int worldX, int worldZ, UrbanEconomyAndProfessionsEngine economy) {
        KingdomState best = null;
        double bestRatioSq = 1.000001;
        for (KingdomState k : kingdoms.values()) {
            double r = getTerritoryRadiusBlocks(k, economy);
            double dx = worldX - k.capitalX;
            double dz = worldZ - k.capitalZ;
            double dSq = dx * dx + dz * dz;
            double rSq = r * r;
            if (dSq <= rSq) {
                double ratioSq = dSq / Math.max(1.0, rSq);
                if (ratioSq < bestRatioSq) {
                    bestRatioSq = ratioSq;
                    best = k;
                }
            }
        }
        return best;
    }

    public Int2ObjectOpenHashMap<KingdomState> getAllKingdoms() {
        return kingdoms;
    }

    public int getActiveWarsCount() {
        int wars = 0;
        for (KingdomState k : kingdoms.values()) {
            if (k.atWarWithKingdomId > k.kingdomId) {
                wars++;
            }
        }
        return wars;
    }

    public int getActiveCaravanCount() {
        return activeCaravans.size();
    }

    private static long packPair(int a, int b) {
        int min = Math.min(a, b);
        int max = Math.max(a, b);
        return (((long) min) << 32) | (max & 0xFFFF_FFFFL);
    }

    private static String toRoman(int n) {
        return switch (n) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            case 6 -> "VI";
            case 7 -> "VII";
            case 8 -> "VIII";
            case 9 -> "IX";
            case 10 -> "X";
            default -> String.valueOf(n);
        };
    }

    public int loadKingdomsOnBoot(
            PostgresBatchFlusher dbFlusher,
            AgentSoARegistry soa,
            UrbanEconomyAndProfessionsEngine economy
    ) {
        String sql = "SELECT kingdom_id, kingdom_name, regime, doctrine, ruler_agent_id, suzerain_kingdom_id, capital_x, capital_z, banner_seed FROM kingdoms WHERE active = TRUE";
        int loaded = 0;
        GovernmentType[] govs = GovernmentType.values();
        BiomeDoctrine[] docs = BiomeDoctrine.values();
        DyeColor[] colors = DyeColor.values();

        try (Connection c = dbFlusher.getDataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             var rs = ps.executeQuery()) {
            while (rs.next()) {
                int id = rs.getInt("kingdom_id");
                String name = rs.getString("kingdom_name");
                int regimeOrd = rs.getShort("regime");
                int docOrd = rs.getShort("doctrine");
                int ruler = rs.getInt("ruler_agent_id");
                int suz = rs.getInt("suzerain_kingdom_id");
                int cx = rs.getInt("capital_x");
                int cz = rs.getInt("capital_z");
                short seed = (short) rs.getLong("banner_seed");

                KingdomState k = new KingdomState(
                        id,
                        name,
                        govs[Math.floorMod(regimeOrd, govs.length)],
                        docs[Math.floorMod(docOrd, docs.length)],
                        cx, cz,
                        colors[Math.floorMod(id * 5, colors.length)],
                        colors[Math.floorMod(id * 11 + 3, colors.length)],
                        seed
                );
                k.rulerAgentId = ruler;
                k.suzerainKingdomId = suz;
                kingdoms.put(id, k);
                economy.getOrCreateLedger(id, id, cx, 72, cz);
                nextKingdomId = Math.max(nextKingdomId, id + 1);
                loaded++;
            }
        } catch (Exception ignored) {
        }

        // Recompute population counts from hydrated living citizens
        for (int i = 0; i < AgentSoARegistry.MAX_WORLD_BOTS; i++) {
            if (soa.aliveFlags[i] == AgentSoARegistry.ALIVE_ACTIVE) {
                KingdomState home = kingdoms.get(soa.kingdomId[i]);
                if (home != null) {
                    home.populationCount++;
                    if (home.rulerAgentId == AgentSoARegistry.NULL_AGENT) {
                        home.rulerAgentId = i;
                    }
                }
            }
        }
        return loaded;
    }

    private void persistKingdomAsync(PostgresBatchFlusher dbFlusher, KingdomState k, short gameDay) {
        Thread.startVirtualThread(() -> {
            String sql = """
                    INSERT INTO kingdoms (kingdom_id, active, kingdom_name, regime, doctrine, ruler_agent_id, suzerain_kingdom_id, tax_rate, law_strictness, capital_x, capital_y, capital_z, banner_seed, founded_day)
                    VALUES (?, TRUE, ?, ?, ?, ?, ?, 0.10, 50, ?, 72, ?, ?, ?)
                    ON CONFLICT (kingdom_id) DO UPDATE SET
                        kingdom_name = EXCLUDED.kingdom_name,
                        regime = EXCLUDED.regime,
                        ruler_agent_id = EXCLUDED.ruler_agent_id,
                        suzerain_kingdom_id = EXCLUDED.suzerain_kingdom_id
                    """;
            try (Connection c = dbFlusher.getDataSource().getConnection();
                 PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setInt(1, k.kingdomId);
                ps.setString(2, k.nameUk);
                ps.setShort(3, (short) k.governmentType.ordinal());
                ps.setShort(4, (short) k.doctrine.ordinal());
                ps.setInt(5, k.rulerAgentId);
                ps.setInt(6, k.suzerainKingdomId);
                ps.setInt(7, k.capitalX);
                ps.setInt(8, k.capitalZ);
                ps.setLong(9, k.heraldrySeed);
                ps.setShort(10, gameDay);
                ps.executeUpdate();
            } catch (Exception ignored) {
            }
        });
    }
}
