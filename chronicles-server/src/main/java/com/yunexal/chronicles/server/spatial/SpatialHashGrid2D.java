package com.yunexal.chronicles.server.spatial;

import com.yunexal.chronicles.server.soa.AgentSoARegistry;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Double-buffered 2D Spatial Hash Grid (64x64 block buckets) providing lock-free O(1)
 * proximity queries for LOD scoring, 12-block rumor diffusion, and combat scanning.
 */
public final class SpatialHashGrid2D {
    public static final int CELL_SHIFT = 6; // 64x64 blocks

    public static final class GridSnapshot {
        private final Long2ObjectOpenHashMap<IntArrayList> buckets;
        private final AgentSoARegistry soa;

        GridSnapshot(Long2ObjectOpenHashMap<IntArrayList> buckets, AgentSoARegistry soa) {
            this.buckets = buckets;
            this.soa = soa;
        }

        public int bucketCount() {
            return buckets.size();
        }

        public void queryRadius(byte dimensionId, double centerX, double centerZ, double radius, IntArrayList outAgentIds) {
            outAgentIds.clear();
            double rSq = radius * radius;
            int minCx = ((int) Math.floor(centerX - radius)) >> CELL_SHIFT;
            int maxCx = ((int) Math.floor(centerX + radius)) >> CELL_SHIFT;
            int minCz = ((int) Math.floor(centerZ - radius)) >> CELL_SHIFT;
            int maxCz = ((int) Math.floor(centerZ + radius)) >> CELL_SHIFT;

            for (int cx = minCx; cx <= maxCx; cx++) {
                for (int cz = minCz; cz <= maxCz; cz++) {
                    IntArrayList list = buckets.get(packCell(cx, cz));
                    if (list == null) continue;
                    int[] elements = list.elements();
                    int size = list.size();
                    for (int i = 0; i < size; i++) {
                        int id = elements[i];
                        if (soa.aliveFlags[id] != AgentSoARegistry.ALIVE_ACTIVE || soa.dimensionId[id] != dimensionId) {
                            continue;
                        }
                        double dx = soa.posX[id] - centerX;
                        double dz = soa.posZ[id] - centerZ;
                        if (dx * dx + dz * dz <= rSq) {
                            outAgentIds.add(id);
                        }
                    }
                }
            }
        }
    }

    private final AgentSoARegistry soa;
    private final AtomicReference<GridSnapshot> publishedSnapshot;
    private final ArrayDeque<IntArrayList> listPool = new ArrayDeque<>(4096);
    private Long2ObjectOpenHashMap<IntArrayList> retiredMap = new Long2ObjectOpenHashMap<>(2048);

    public SpatialHashGrid2D(AgentSoARegistry soa) {
        this.soa = soa;
        this.publishedSnapshot = new AtomicReference<>(new GridSnapshot(new Long2ObjectOpenHashMap<>(16), soa));
    }

    public static long packBlockCell(int blockX, int blockZ) {
        return packCell(blockX >> CELL_SHIFT, blockZ >> CELL_SHIFT);
    }

    public static long packCell(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFF_FFFFL);
    }

    public synchronized void rebuildAndSwap() {
        Long2ObjectOpenHashMap<IntArrayList> nextMap = retiredMap;
        for (IntArrayList used : nextMap.values()) {
            used.clear();
            if (listPool.size() < 8192) {
                listPool.push(used);
            }
        }
        nextMap.clear();

        for (int id = 0; id < AgentSoARegistry.MAX_WORLD_BOTS; id++) {
            if (soa.aliveFlags[id] != AgentSoARegistry.ALIVE_ACTIVE) {
                continue;
            }
            int cx = ((int) Math.floor(soa.posX[id])) >> CELL_SHIFT;
            int cz = ((int) Math.floor(soa.posZ[id])) >> CELL_SHIFT;
            long key = packCell(cx, cz);
            IntArrayList bucket = nextMap.get(key);
            if (bucket == null) {
                bucket = listPool.isEmpty() ? new IntArrayList(16) : listPool.pop();
                nextMap.put(key, bucket);
            }
            bucket.add(id);
        }

        GridSnapshot prev = publishedSnapshot.getAndSet(new GridSnapshot(nextMap, soa));
        this.retiredMap = prev.buckets;
    }

    public GridSnapshot acquireReadSnapshot() {
        return publishedSnapshot.get();
    }
}
