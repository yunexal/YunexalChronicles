package com.yunexal.chronicles.server.soa;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

import java.util.Arrays;
import java.util.BitSet;
import java.util.UUID;

/**
 * Contiguous Structure-of-Arrays (SoA) master store for up to 20,000 simulated citizens.
 * Zero per-bot heap objects on simulation hot paths; fits inside L3 CPU cache.
 */
public final class AgentSoARegistry {
    public static final int MAX_WORLD_BOTS = 20_000;
    public static final int NULL_AGENT = -1;
    public static final long BOT_UUID_MSB_TAG = 0xCB07_0000_0000_0000L;
    public static final long BOT_UUID_MSB_MASK = 0xFFFF_0000_0000_0000L;

    public static final byte ALIVE_FREE = 0;
    public static final byte ALIVE_ACTIVE = 1;
    public static final byte ALIVE_CORPSE_PENDING = 2;

    public static final byte LOD_TIER_0_NMS = 0;
    public static final byte LOD_TIER_1_REGIONAL = 1;
    public static final byte LOD_TIER_2_MACRO = 2;

    // Lifecycle & Identity
    public final byte[] aliveFlags = new byte[MAX_WORLD_BOTS];
    public final byte[] lodTier = new byte[MAX_WORLD_BOTS];
    public final long[] uuidMost = new long[MAX_WORLD_BOTS];
    public final long[] uuidLeast = new long[MAX_WORLD_BOTS];
    public final int[] firstNameId = new int[MAX_WORLD_BOTS];
    public final int[] dynastyNameId = new int[MAX_WORLD_BOTS];
    public final short[] skinVariantId = new short[MAX_WORLD_BOTS];

    // Spatial & Kinematics
    public final double[] posX = new double[MAX_WORLD_BOTS];
    public final double[] posY = new double[MAX_WORLD_BOTS];
    public final double[] posZ = new double[MAX_WORLD_BOTS];
    public final float[] velX = new float[MAX_WORLD_BOTS];
    public final float[] velY = new float[MAX_WORLD_BOTS];
    public final float[] velZ = new float[MAX_WORLD_BOTS];
    public final float[] yaw = new float[MAX_WORLD_BOTS];
    public final float[] pitch = new float[MAX_WORLD_BOTS];
    public final byte[] dimensionId = new byte[MAX_WORLD_BOTS];

    // Vitals & Political Affiliation
    public final float[] health = new float[MAX_WORLD_BOTS];
    public final float[] maxHealth = new float[MAX_WORLD_BOTS];
    public final float[] hunger = new float[MAX_WORLD_BOTS];
    public final int[] kingdomId = new int[MAX_WORLD_BOTS];
    public final int[] settlementId = new int[MAX_WORLD_BOTS];
    public final byte[] professionId = new byte[MAX_WORLD_BOTS];
    public final short[] birthGameDay = new short[MAX_WORLD_BOTS];

    // Runtime combat/task flags
    public final boolean[] inCombat = new boolean[MAX_WORLD_BOTS];
    public final int[] carriedRelicId = new int[MAX_WORLD_BOTS];
    public final byte[][] inventoryNbt = new byte[MAX_WORLD_BOTS][];
    public final byte[][] airborneBlob = new byte[MAX_WORLD_BOTS][];

    private final IntArrayFIFOQueue freeIds = new IntArrayFIFOQueue(MAX_WORLD_BOTS);
    private final Long2IntOpenHashMap uuidHashToAgentId = new Long2IntOpenHashMap(MAX_WORLD_BOTS * 2);
    private final BitSet dirtyAgents = new BitSet(MAX_WORLD_BOTS);
    private int activeCount = 0;
    private long serialCounter = 1L;

    public AgentSoARegistry() {
        uuidHashToAgentId.defaultReturnValue(NULL_AGENT);
        Arrays.fill(carriedRelicId, -1);
        Arrays.fill(kingdomId, -1);
        Arrays.fill(settlementId, -1);
        for (int i = 0; i < MAX_WORLD_BOTS; i++) {
            freeIds.enqueue(i);
        }
    }

    public synchronized UUID mintBotUuid() {
        long serial = serialCounter++;
        long msb = BOT_UUID_MSB_TAG | (serial & 0x0000_FFFF_FFFF_FFFFL);
        long lsb = 0x8000_0000_0000_0000L | ((serial * 0x9E3779B97F4A7C15L) & 0x3FFF_FFFF_FFFF_FFFFL);
        return new UUID(msb, lsb);
    }

    public static boolean isChronicleBotUuid(UUID uuid) {
        return uuid != null && (uuid.getMostSignificantBits() & BOT_UUID_MSB_MASK) == BOT_UUID_MSB_TAG;
    }

    public synchronized int allocateAgent(UUID uuid) {
        if (activeCount >= MAX_WORLD_BOTS || freeIds.isEmpty()) {
            return NULL_AGENT;
        }
        int id = freeIds.dequeueInt();
        configureSlot(id, uuid);
        return id;
    }

    public synchronized boolean hydrateSpecificSlot(int id, UUID uuid) {
        if (id < 0 || id >= MAX_WORLD_BOTS || aliveFlags[id] == ALIVE_ACTIVE) {
            return false;
        }
        // Rebuild freeIds lazily or allow boot-time hydration before allocation
        configureSlot(id, uuid);
        return true;
    }

    public synchronized void rebuildFreeListAfterBootHydration() {
        freeIds.clear();
        activeCount = 0;
        for (int i = 0; i < MAX_WORLD_BOTS; i++) {
            if (aliveFlags[i] == ALIVE_ACTIVE) {
                activeCount++;
            } else {
                freeIds.enqueue(i);
            }
        }
    }

    private void configureSlot(int id, UUID uuid) {
        aliveFlags[id] = ALIVE_ACTIVE;
        lodTier[id] = LOD_TIER_2_MACRO;
        uuidMost[id] = uuid.getMostSignificantBits();
        uuidLeast[id] = uuid.getLeastSignificantBits();
        velX[id] = 0f;
        velY[id] = 0f;
        velZ[id] = 0f;
        health[id] = 20.0f;
        maxHealth[id] = 20.0f;
        hunger[id] = 20.0f;
        inCombat[id] = false;
        carriedRelicId[id] = -1;
        uuidHashToAgentId.put(mixUuid(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits()), id);
        dirtyAgents.set(id);
        activeCount++;
    }

    public synchronized void releaseAgent(int id) {
        if (id < 0 || id >= MAX_WORLD_BOTS || aliveFlags[id] == ALIVE_FREE) {
            return;
        }
        uuidHashToAgentId.remove(mixUuid(uuidMost[id], uuidLeast[id]));
        aliveFlags[id] = ALIVE_FREE;
        lodTier[id] = LOD_TIER_2_MACRO;
        inCombat[id] = false;
        carriedRelicId[id] = -1;
        inventoryNbt[id] = null;
        airborneBlob[id] = null;
        dirtyAgents.clear(id);
        activeCount = Math.max(0, activeCount - 1);
        freeIds.enqueue(id);
    }

    public synchronized int findByUuid(UUID uuid) {
        return uuidHashToAgentId.get(mixUuid(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits()));
    }

    public UUID getUuid(int id) {
        return new UUID(uuidMost[id], uuidLeast[id]);
    }

    public synchronized void markDirty(int id) {
        if (id >= 0 && id < MAX_WORLD_BOTS) {
            dirtyAgents.set(id);
        }
    }

    public synchronized int drainDirtyBatch(int[] outIds, int maxBatch) {
        int count = 0;
        int idx = dirtyAgents.nextSetBit(0);
        while (idx >= 0 && count < maxBatch) {
            dirtyAgents.clear(idx);
            if (aliveFlags[idx] == ALIVE_ACTIVE) {
                outIds[count++] = idx;
            }
            idx = dirtyAgents.nextSetBit(idx + 1);
        }
        return count;
    }

    public synchronized int getDirtyCount() {
        return dirtyAgents.cardinality();
    }

    public synchronized int getActiveCount() {
        return activeCount;
    }

    public static long mixUuid(long msb, long lsb) {
        long h = msb ^ Long.rotateLeft(lsb * 0x9E3779B97F4A7C15L, 31);
        h ^= (h >>> 33);
        h *= 0xff51afd7ed558ccdL;
        h ^= (h >>> 33);
        return h;
    }
}
