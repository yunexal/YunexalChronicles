package com.yunexal.chronicles.server.economy;

import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 12 Skill-Leveling Professions, Central Warehouse Supply/Demand Price Discovery,
 * Anti-Grief Placed-Block Bitset, and Foot-Traffic Road Evolution Heatmap.
 */
public final class UrbanEconomyAndProfessionsEngine {
    public static final int NUM_PROFESSIONS = 13;
    public static final int NUM_COMMODITIES = 18;

    // Commodity indices
    public static final int COM_OAK_LOG = 0;
    public static final int COM_COBBLESTONE = 1;
    public static final int COM_COAL = 2;
    public static final int COM_RAW_IRON = 3;
    public static final int COM_IRON_INGOT = 4;
    public static final int COM_BREAD = 5;
    public static final int COM_TOOLS_PICKAXE = 6;
    public static final int COM_WEAPONS_SWORD = 7;
    public static final int COM_ARMOR_PLATE = 8;
    public static final int COM_POTION_BREW = 9;
    public static final int COM_GUNPOWDER = 10;
    public static final int COM_PHANTOM_MEMBRANE = 11;
    public static final int COM_MACE = 12;
    public static final int COM_ELYTRA = 13;
    public static final int COM_LANTERN = 14;
    public static final int COM_ARROWS = 15;
    public static final int COM_SAND = 16;
    public static final int COM_GLASS = 17;

    private static final float[] BASE_PRICES = {
            2.0f, 1.0f, 3.0f, 5.0f, 8.0f, 2.5f, 18.0f, 20.0f,
            35.0f, 14.0f, 9.0f, 22.0f, 240.0f, 300.0f, 6.0f, 1.5f, 1.0f, 4.0f
    };

    public enum ProfessionType {
        UNEMPLOYED_YOUTH,
        MINER,
        LUMBERJACK,
        FARMER,
        SMELTER,
        BLACKSMITH,
        ALCHEMIST_TAVERNKEEPER,
        ARCHITECT,
        BUILDER,
        GUARD,
        AIRBORNE_GUARD,
        GRAVEDIGGER,
        COURIER
    }

    public static final class SettlementLedger {
        public final int settlementId;
        public final int kingdomId;
        public int centerX;
        public int centerY;
        public int centerZ;
        public long treasuryCoins = 0L;
        public int bedCapacity = 4; // Primitive campfire start; grows ONLY as real huts are built!
        public int builtBlocks = 0;
        public boolean hasCraftingTable = false;
        public boolean hasFurnace = false;
        public boolean hasStorageChest = false;
        public byte techEra = 0; // 0=Primitive Colony, 1=Wood/Stone Village, 2=Iron Kingdom, 3=Airborne Empire
        public BlockPos craftingTablePos = null;
        public final List<BlockPos> furnacePositions = new ArrayList<>(4);
        public final List<BlockPos> chestPositions = new ArrayList<>(8);
        public final List<BlockPos> shelterHomes = new ArrayList<>(12);
        public final int[] stock = new int[NUM_COMMODITIES];
        public final int[] targetPar = new int[NUM_COMMODITIES];
        public final float[] unitPrice = new float[NUM_COMMODITIES];

        public SettlementLedger(int settlementId, int kingdomId, int cx, int cy, int cz) {
            this.settlementId = settlementId;
            this.kingdomId = kingdomId;
            this.centerX = cx;
            this.centerY = cy;
            this.centerZ = cz;
            Arrays.fill(targetPar, 128);
            targetPar[COM_BREAD] = 320;
            targetPar[COM_MACE] = 6;
            targetPar[COM_ELYTRA] = 8;
            // True WorldBox survival: ZERO free starting stock — every log, stone, loaf, and ingot is gathered!
            recalculatePrices();
        }

        public void recalculatePrices() {
            for (int c = 0; c < NUM_COMMODITIES; c++) {
                double ratio = (double) (targetPar[c] + 16) / (double) Math.max(1, stock[c] + 16);
                float mult = (float) Math.clamp(Math.pow(ratio, 1.35), 0.25, 6.00);
                unitPrice[c] = BASE_PRICES[c] * mult;
            }
        }
    }

    public final byte[] skills = new byte[AgentSoARegistry.MAX_WORLD_BOTS * NUM_PROFESSIONS];
    public final int[] coinPurse = new int[AgentSoARegistry.MAX_WORLD_BOTS];

    private final Int2ObjectOpenHashMap<SettlementLedger> ledgers = new Int2ObjectOpenHashMap<>(512);
    private final LongOpenHashSet artificialPlacedBlocks = new LongOpenHashSet(65_536);
    private final ReentrantReadWriteLock artificialLock = new ReentrantReadWriteLock();
    private final Long2ObjectOpenHashMap<short[]> chunkTrafficHeatmaps = new Long2ObjectOpenHashMap<>(2048);

    public synchronized SettlementLedger getOrCreateLedger(int settlementId, int kingdomId, int cx, int cy, int cz) {
        SettlementLedger l = ledgers.get(settlementId);
        if (l == null) {
            l = new SettlementLedger(settlementId, kingdomId, cx, cy, cz);
            ledgers.put(settlementId, l);
        }
        return l;
    }

    public synchronized SettlementLedger getLedger(int settlementId) {
        return ledgers.get(settlementId);
    }

    public synchronized Iterable<SettlementLedger> allLedgers() {
        return ledgers.values();
    }

    public byte getSkill(int agentId, ProfessionType prof) {
        return skills[agentId * NUM_PROFESSIONS + prof.ordinal()];
    }

    public void addSkillXp(int agentId, ProfessionType prof, int delta) {
        int idx = agentId * NUM_PROFESSIONS + prof.ordinal();
        skills[idx] = (byte) Math.min(100, skills[idx] + delta);
    }

    public static long packBlock(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    public void markArtificialBlock(int x, int y, int z) {
        long packed = packBlock(x, y, z);
        artificialLock.writeLock().lock();
        try {
            artificialPlacedBlocks.add(packed);
        } finally {
            artificialLock.writeLock().unlock();
        }
    }

    public void unmarkArtificialBlock(int x, int y, int z) {
        long packed = packBlock(x, y, z);
        artificialLock.writeLock().lock();
        try {
            artificialPlacedBlocks.remove(packed);
        } finally {
            artificialLock.writeLock().unlock();
        }
    }

    public boolean isArtificialBlock(int x, int y, int z) {
        long packed = packBlock(x, y, z);
        artificialLock.readLock().lock();
        try {
            return artificialPlacedBlocks.contains(packed);
        } finally {
            artificialLock.readLock().unlock();
        }
    }

    public boolean isArtificialBlock(BlockPos pos) {
        return pos != null && isArtificialBlock(pos.getX(), pos.getY(), pos.getZ());
    }

    /**
     * Records a citizen or caravan footstep and returns the updated step heat for road evolution:
     * >= 35 -> DIRT_PATH, >= 140 -> COBBLESTONE + LANTERN streetlamps.
     */
    public synchronized short recordFootstep(int worldX, int worldZ, int weight) {
        long chunkKey = (((long) (worldX >> 4)) << 32) | ((worldZ >> 4) & 0xFFFF_FFFFL);
        short[] grid = chunkTrafficHeatmaps.get(chunkKey);
        if (grid == null) {
            grid = new short[256];
            chunkTrafficHeatmaps.put(chunkKey, grid);
        }
        int cell = ((worldX & 15) << 4) | (worldZ & 15);
        int updated = Math.min(1_000, grid[cell] + weight);
        grid[cell] = (short) updated;
        return (short) updated;
    }

    public synchronized void decayRoadHeatmapsDaily() {
        for (short[] grid : chunkTrafficHeatmaps.values()) {
            for (int i = 0; i < 256; i++) {
                grid[i] = (short) (grid[i] * 0.92f);
            }
        }
    }
}
