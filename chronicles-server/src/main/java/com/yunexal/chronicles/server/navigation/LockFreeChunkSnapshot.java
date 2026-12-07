package com.yunexal.chronicles.server.navigation;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.FluidState;

/**
 * Immutable, lock-free BlockGetter snapshot of chunk PalettedContainer<BlockState> sections.
 * Implements Minecraft's BlockGetter directly (like Borya's Snapshot) so exact VoxelShape
 * collision queries (state.getCollisionShape(snap, pos)) run safely on Java 21 Virtual Threads
 * with zero ServerLevel contention.
 */
public final class LockFreeChunkSnapshot implements BlockGetter {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState UNKNOWN_WALL = Blocks.BEDROCK.defaultBlockState();

    public static final class CapturedChunk {
        private final int minSectionY;
        private final PalettedContainer<BlockState>[] sections;

        private CapturedChunk(int minSectionY, PalettedContainer<BlockState>[] sections) {
            this.minSectionY = minSectionY;
            this.sections = sections;
        }

        public BlockState getBlockState(int localX, int worldY, int localZ) {
            int secIdx = (worldY >> 4) - minSectionY;
            if (secIdx < 0 || secIdx >= sections.length) {
                return AIR;
            }
            PalettedContainer<BlockState> container = sections[secIdx];
            if (container == null) {
                return AIR;
            }
            return container.get(localX & 15, worldY & 15, localZ & 15);
        }
    }

    private final Long2ObjectOpenHashMap<CapturedChunk> chunks;
    private final int minY;
    private final int height;

    private LockFreeChunkSnapshot(Long2ObjectOpenHashMap<CapturedChunk> chunks, int minY, int height) {
        this.chunks = chunks;
        this.minY = minY;
        this.height = height;
    }

    @SuppressWarnings("unchecked")
    public static LockFreeChunkSnapshot captureRegion(ServerLevel level, int centerBlockX, int centerBlockZ, int chunkRadius) {
        int centerCx = centerBlockX >> 4;
        int centerCz = centerBlockZ >> 4;
        int diameter = chunkRadius * 2 + 1;
        Long2ObjectOpenHashMap<CapturedChunk> map = new Long2ObjectOpenHashMap<>(diameter * diameter * 2);

        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int cx = centerCx + dx;
                int cz = centerCz + dz;
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                LevelChunkSection[] rawSections = chunk.getSections();
                PalettedContainer<BlockState>[] copied = new PalettedContainer[rawSections.length];
                for (int i = 0; i < rawSections.length; i++) {
                    LevelChunkSection sec = rawSections[i];
                    if (sec != null && !sec.hasOnlyAir()) {
                        copied[i] = sec.getStates().copy();
                    }
                }
                map.put(ChunkPos.asLong(cx, cz), new CapturedChunk(chunk.getMinY() >> 4, copied));
            }
        }
        return new LockFreeChunkSnapshot(map, level.getMinY(), level.getHeight());
    }

    public BlockState getBlockState(int x, int y, int z) {
        if (y < minY || y >= minY + height) {
            return AIR;
        }
        CapturedChunk chunk = chunks.get(ChunkPos.asLong(x >> 4, z >> 4));
        if (chunk == null) {
            return UNKNOWN_WALL;
        }
        return chunk.getBlockState(x & 15, y, z & 15);
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return getBlockState(pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    public BlockState getBlockStateIfLoaded(BlockPos pos) {
        return chunks.containsKey(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4))
                ? getBlockState(pos)
                : null;
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public FluidState getFluidIfLoaded(BlockPos pos) {
        BlockState state = getBlockStateIfLoaded(pos);
        return state != null ? state.getFluidState() : null;
    }

    @Override
    public int getHeight() {
        return height;
    }

    @Override
    public int getMinY() {
        return minY;
    }
}
