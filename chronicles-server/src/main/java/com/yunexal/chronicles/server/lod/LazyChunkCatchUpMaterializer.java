package com.yunexal.chronicles.server.lod;

import com.yunexal.chronicles.server.building.HouseBlueprints;
import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Lazy Chunk Catch-Up Materializer (Phase 10.2):
 *
 * When remote Tier-2 towns construct cottages, wear roads, or erect gravestones in unloaded chunks
 * (with zero chunk-loading during macro simulation), deltas are buffered per ChunkPos key.
 * When a human player explores that chunk, complete architectural Cottages (from HouseBlueprints!),
 * dirt/cobble roads, and gravestones materialize strictly under <= 1.2 ms/tick main-thread budget.
 */
public final class LazyChunkCatchUpMaterializer {
    public static final long BUDGET_NANOS_PER_TICK = 1_200_000L;

    public enum StampKind {
        ROAD_WEAR,
        COTTAGE_FOUNDATION,
        GRAVESTONE
    }

    public record DeferredStamp(int worldX, int worldZ, StampKind kind) {}

    private final UrbanEconomyAndProfessionsEngine economy;
    private final Long2ObjectOpenHashMap<List<DeferredStamp>> pendingByChunk = new Long2ObjectOpenHashMap<>(2048);
    private final LongOpenHashSet builtCottageChunks = new LongOpenHashSet(1024);
    private final ArrayDeque<DeferredStamp> readyMainThreadQueue = new ArrayDeque<>(512);

    public LazyChunkCatchUpMaterializer(UrbanEconomyAndProfessionsEngine economy) {
        this.economy = economy;
    }

    public synchronized void enqueueDeferredRoadOrCottageStamp(int worldX, int worldZ, StampKind kind) {
        long chunkKey = ChunkPos.asLong(worldX >> 4, worldZ >> 4);
        if (kind == StampKind.COTTAGE_FOUNDATION && builtCottageChunks.contains(chunkKey)) {
            return;
        }
        List<DeferredStamp> list = pendingByChunk.computeIfAbsent(chunkKey, k -> new ArrayList<>(8));
        if (list.size() < 24) {
            list.add(new DeferredStamp(worldX, worldZ, kind));
        }
    }

    public synchronized void onChunkLoaded(int chunkX, int chunkZ) {
        long key = ChunkPos.asLong(chunkX, chunkZ);
        List<DeferredStamp> stamps = pendingByChunk.remove(key);
        if (stamps != null && !stamps.isEmpty()) {
            readyMainThreadQueue.addAll(stamps);
        }
    }

    public void drainBudgetedOnMainThread(ServerLevel level) {
        if (readyMainThreadQueue.isEmpty()) {
            return;
        }
        long deadline = System.nanoTime() + BUDGET_NANOS_PER_TICK;
        while (!readyMainThreadQueue.isEmpty() && System.nanoTime() < deadline) {
            DeferredStamp s;
            synchronized (this) {
                s = readyMainThreadQueue.pollFirst();
            }
            if (s == null) break;
            if (!level.hasChunk(s.worldX() >> 4, s.worldZ() >> 4)) {
                continue;
            }
            applyStamp(level, s);
        }
    }

    private void applyStamp(ServerLevel level, DeferredStamp s) {
        int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, s.worldX(), s.worldZ()) - 1;
        if (surfaceY <= level.getSeaLevel()) return;
        BlockPos ground = new BlockPos(s.worldX(), surfaceY, s.worldZ());

        switch (s.kind()) {
            case ROAD_WEAR -> {
                var state = level.getBlockState(ground);
                if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT)) {
                    level.setBlock(ground, Blocks.DIRT_PATH.defaultBlockState(), 3);
                } else if (state.is(Blocks.DIRT_PATH)) {
                    level.setBlock(ground, Blocks.COBBLESTONE.defaultBlockState(), 3);
                    economy.markArtificialBlock(ground.getX(), ground.getY(), ground.getZ());
                }
            }
            case COTTAGE_FOUNDATION -> {
                long ck = ChunkPos.asLong(s.worldX() >> 4, s.worldZ() >> 4);
                if (!builtCottageChunks.add(ck)) {
                    return; // Strictly at most 1 clean cottage per chunk for remote towns!
                }
                int baseX = ((s.worldX() >> 4) << 4) + 4;
                int baseZ = ((s.worldZ() >> 4) << 4) + 4;
                int baseY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, baseX + 3, baseZ + 3);
                if (baseY <= level.getSeaLevel() + 1) return;
                BlockPos origin = new BlockPos(baseX, baseY, baseZ);
                if (!level.getBlockState(origin.offset(3, -1, 3)).getFluidState().isEmpty()) return;

                // Materialize an authentic pitched-roof Cottage cleanly
                for (var step : HouseBlueprints.getBlueprintSteps(HouseBlueprints.BuildingType.PEASANT_COTTAGE)) {
                    BlockPos p = origin.offset(step.dx(), step.dy(), step.dz());
                    if (step.supportBelow()) {
                        for (int down = 1; down <= 3; down++) {
                            BlockPos sub = p.below(down);
                            if (level.getBlockState(sub).isAir() || level.getBlockState(sub).canBeReplaced()) {
                                level.setBlock(sub, Blocks.COBBLESTONE.defaultBlockState(), 2);
                                economy.markArtificialBlock(sub.getX(), sub.getY(), sub.getZ());
                            }
                        }
                    }
                    if (step.atomicDoor()) {
                        BlockState lower = step.primaryState();
                        level.setBlock(p, lower, 2);
                        level.setBlock(p.above(), lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), 2);
                        economy.markArtificialBlock(p.getX(), p.getY(), p.getZ());
                        economy.markArtificialBlock(p.getX(), p.getY() + 1, p.getZ());
                    } else if (step.atomicBed()) {
                        BlockPos head = p.relative(step.facingDir());
                        level.setBlock(p, step.primaryState(), 2);
                        level.setBlock(head, step.primaryState().setValue(BedBlock.PART, BedPart.HEAD), 2);
                        economy.markArtificialBlock(p.getX(), p.getY(), p.getZ());
                        economy.markArtificialBlock(head.getX(), head.getY(), head.getZ());
                    } else {
                        level.setBlock(p, step.primaryState(), 2);
                        economy.markArtificialBlock(p.getX(), p.getY(), p.getZ());
                    }
                }
                // Clear interior air inside cottage cleanly
                for (int dy = 1; dy <= 3; dy++) {
                    for (int dx = 1; dx <= 5; dx++) {
                        for (int dz = 1; dz <= 5; dz++) {
                            BlockPos cell = origin.offset(dx, dy, dz);
                            if (!economy.isArtificialBlock(cell)) {
                                level.setBlock(cell, Blocks.AIR.defaultBlockState(), 2);
                            }
                        }
                    }
                }
            }
            case GRAVESTONE -> {
                BlockPos headstone = ground.above();
                if (level.getBlockState(headstone).isAir()) {
                    level.setBlock(headstone, Blocks.MOSSY_COBBLESTONE_WALL.defaultBlockState(), 3);
                    economy.markArtificialBlock(headstone.getX(), headstone.getY(), headstone.getZ());
                }
            }
        }
    }
}
