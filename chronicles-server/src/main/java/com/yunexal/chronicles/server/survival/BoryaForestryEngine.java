package com.yunexal.chronicles.server.survival;

import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.navigation.BoryaTerrain;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Ported directly from Borya (mcfriend) wood/Trees.java + Chops.java + task/СажаетРощу:
 *  - Full 3D-BFS connected natural tree analysis (up to 72 logs within +-8m radius),
 *  - Strictly verifies >= 4 natural LeavesBlock.PERSISTENT == false, zero artificial blocks,
 *    and avoids disturbing BEE_NEST / BEEHIVE trees within 4 blocks!
 *  - Sorts trunk logs bottom-to-top so citizens fell ENTIRE trees cleanly (no floating treetops!),
 *  - Automatically replants the matching sapling (OAK/BIRCH/SPRUCE/DARK_OAK/ACACIA/JUNGLE) on the
 *    stump dirt/grass block so colonies sustain renewable forests!
 */
public final class BoryaForestryEngine {
    private static final int MAX_LOGS_PER_TREE = 72;
    private static final int MAX_LATERAL_SPREAD = 8;
    private static final int MIN_NATURAL_LEAVES = 4;

    public record NaturalTreePlan(
            BlockPos stumpPos,
            Block logBlockType,
            List<BlockPos> orderedLogsBottomUp
    ) {}

    private BoryaForestryEngine() {
    }

    /**
     * Scans a candidate log via 3D BFS to verify it is a genuine natural tree (never a house/bridge!)
     * and returns all connected logs sorted bottom-to-top.
     */
    public static NaturalTreePlan analyzeNaturalTree(
            ServerLevel level,
            BlockPos seedLog,
            UrbanEconomyAndProfessionsEngine economy
    ) {
        if (economy.isArtificialBlock(seedLog.getX(), seedLog.getY(), seedLog.getZ())) {
            return null;
        }
        BlockState firstState = level.getBlockState(seedLog);
        if (!firstState.is(BlockTags.LOGS)) {
            return null;
        }
        Block species = firstState.getBlock();

        LongOpenHashSet seen = new LongOpenHashSet(64);
        ArrayDeque<BlockPos> queue = new ArrayDeque<>(64);
        List<BlockPos> logs = new ArrayList<>(24);

        BlockPos start = seedLog.immutable();
        seen.add(start.asLong());
        queue.add(start);

        while (!queue.isEmpty()) {
            BlockPos cur = queue.poll();
            if (economy.isArtificialBlock(cur.getX(), cur.getY(), cur.getZ())) {
                return null; // Connected to a player/builder structure -> ABORT!
            }
            logs.add(cur);
            if (logs.size() > MAX_LOGS_PER_TREE) {
                return null; // Too massive / unnatural structure
            }
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        BlockPos next = cur.offset(dx, dy, dz);
                        if (Math.abs(next.getX() - start.getX()) > MAX_LATERAL_SPREAD
                                || Math.abs(next.getZ() - start.getZ()) > MAX_LATERAL_SPREAD) {
                            continue;
                        }
                        if (!seen.add(next.asLong())) continue;
                        if (level.getBlockState(next).is(species)) {
                            queue.add(next);
                        }
                    }
                }
            }
        }

        // Verify >= 4 natural non-persistent leaves attached around top half of tree, and NO bee nests!
        logs.sort(Comparator.comparingInt((BlockPos p) -> p.getY())
                .thenComparingInt(p -> p.getX())
                .thenComparingInt(p -> p.getZ()));
        BlockPos stump = logs.getFirst();
        BlockPos crownAnchor = logs.getLast();

        int naturalLeaves = 0;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -2; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    BlockPos p = crownAnchor.offset(dx, dy, dz);
                    BlockState s = level.getBlockState(p);
                    if (s.is(Blocks.BEE_NEST) || s.is(Blocks.BEEHIVE)) {
                        return null; // Borya's bee-nest safety rule!
                    }
                    if (s.is(BlockTags.LEAVES)
                            && s.hasProperty(LeavesBlock.PERSISTENT)
                            && !s.getValue(LeavesBlock.PERSISTENT)) {
                        naturalLeaves++;
                    }
                }
            }
        }
        if (naturalLeaves < MIN_NATURAL_LEAVES) {
            return null;
        }
        return new NaturalTreePlan(stump, species, logs);
    }

    /**
     * Ported from Borya task/СажаетРощу:
     * Once a tree stump is felled, plants a matching sapling on the soil underneath if soil is valid!
     */
    public static boolean replantSaplingAtStump(ServerLevel level, BlockPos stumpPos, Block logBlockType) {
        BlockPos soil = stumpPos.below();
        BlockState soilState = level.getBlockState(soil);
        if (!soilState.is(BlockTags.DIRT) && !soilState.is(Blocks.GRASS_BLOCK) && !soilState.is(Blocks.PODZOL)) {
            return false;
        }
        if (!level.getBlockState(stumpPos).isAir()) {
            return false;
        }
        Block sapling = saplingForLog(logBlockType);
        if (sapling != null) {
            level.setBlock(stumpPos, sapling.defaultBlockState(), 3);
            return true;
        }
        return false;
    }

    public static BlockPos findStandableSpotNextToTree(ServerLevel level, BlockPos stumpPos) {
        for (int[] off : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, -1}, {1, -1}, {-1, 1}}) {
            int ax = stumpPos.getX() + off[0];
            int az = stumpPos.getZ() + off[1];
            int ay = BoryaTerrain.findSafeDryGroundY(level, ax, az);
            BlockPos cand = new BlockPos(ax, ay, az);
            if (!BoryaTerrain.wet(level, cand)
                    && Math.abs(ay - stumpPos.getY()) <= 2
                    && BoryaTerrain.standable(level, cand, BoryaTerrain.PLAYER_HEIGHT)) {
                return cand;
            }
        }
        return null;
    }

    private static Block saplingForLog(Block log) {
        if (log == Blocks.OAK_LOG) return Blocks.OAK_SAPLING;
        if (log == Blocks.BIRCH_LOG) return Blocks.BIRCH_SAPLING;
        if (log == Blocks.SPRUCE_LOG) return Blocks.SPRUCE_SAPLING;
        if (log == Blocks.DARK_OAK_LOG) return Blocks.DARK_OAK_SAPLING;
        if (log == Blocks.ACACIA_LOG) return Blocks.ACACIA_SAPLING;
        if (log == Blocks.JUNGLE_LOG) return Blocks.JUNGLE_SAPLING;
        if (log == Blocks.CHERRY_LOG) return Blocks.CHERRY_SAPLING;
        return Blocks.OAK_SAPLING;
    }
}
