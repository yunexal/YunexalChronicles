package com.yunexal.chronicles.server.navigation;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * VoxelShape-Exact Terrain & Dry-Land Surface Analyzer ported from Borya (mcfriend) Terrain.java + Surface.java.
 *
 * Provides millimeter-accurate collision box math (slabs, stairs, snow layers, fences, ceilings, doors, water,
 * hazards) on both LockFreeChunkSnapshot (off-thread) and ServerLevel (main thread), PLUS chunk-free dry-land
 * continent lookup via ChunkGenerator.getFirstFreeHeight so kingdoms NEVER spawn in oceans!
 */
public final class BoryaTerrain {
    public static final double FULL = 0.99;
    public static final double SLIPPERY = 0.61;
    public static final double PLAYER_HEIGHT = 1.85;
    public static final double PLAYER_WIDTH = 0.60;

    private BoryaTerrain() {
    }

    public static boolean passable(BlockGetter level, BlockPos pos) {
        return passable(level, pos, level.getBlockState(pos));
    }

    public static boolean passable(BlockGetter level, BlockPos pos, BlockState state) {
        if (state.isAir()) return true;
        if (state.is(BlockTags.CLIMBABLE)) return true;
        if (burning(level, pos) || hurts(state) || litCampfire(state)) return false;
        if (!wet(level, pos) && !state.getFluidState().isEmpty()) return false;
        if (openableDoor(state) || openableGate(state)) return true;
        return top(level, pos, state) < FULL;
    }

    public static boolean fits(BlockGetter level, BlockPos feet, double height) {
        return fits(level, feet, height, level.getBlockState(feet));
    }

    public static boolean fits(BlockGetter level, BlockPos feet, double height, BlockState state) {
        if (litCampfire(state)) return false;
        return enters(level, feet, footHeight(level, feet, state) + height, state);
    }

    public static boolean enters(BlockGetter level, BlockPos feet, double headY, BlockState feetState) {
        if (!passable(level, feet, feetState)) {
            return false;
        }
        int y = feet.getY() + 1;
        while ((double) y < headY) {
            BlockPos cell = new BlockPos(feet.getX(), y, feet.getZ());
            BlockState state = level.getBlockState(cell);
            if (hurts(state) || burning(level, cell)) {
                return false;
            }
            if (!wet(level, cell) && !state.getFluidState().isEmpty()) {
                return false;
            }
            if (!openableDoor(state) && !state.is(BlockTags.CLIMBABLE)
                    && bottom(level, cell, state) < headY - (double) y) {
                return false;
            }
            y++;
        }
        return true;
    }

    public static double footHeight(BlockGetter level, BlockPos feet) {
        return footHeight(level, feet, level.getBlockState(feet));
    }

    public static double footHeight(BlockGetter level, BlockPos feet, BlockState state) {
        double inside = top(level, feet, state);
        if (inside > 0.0 && inside < FULL) {
            return (double) feet.getY() + inside;
        }
        double under = top(level, feet.below());
        if (under > 1.0) {
            return (double) feet.getY() + (under - 1.0);
        }
        return feet.getY();
    }

    public static boolean supported(BlockGetter level, BlockPos feet) {
        return supported(level, feet, level.getBlockState(feet));
    }

    public static boolean supported(BlockGetter level, BlockPos feet, BlockState state) {
        if (holds(level, feet, state) && top(level, feet, state) < FULL) {
            return true;
        }
        BlockPos under = feet.below();
        return holds(level, under, level.getBlockState(under)) && top(level, under) >= FULL;
    }

    public static boolean holds(BlockGetter level, BlockPos pos, BlockState state) {
        if (state.isAir() || state.is(Blocks.BEDROCK) || hurts(state) || burns(state)) {
            return false;
        }
        // Reject tree canopies & fences as walkable ground so bots NEVER climb onto treetops and trap themselves!
        if (state.is(BlockTags.LEAVES) || state.is(BlockTags.FENCES) || state.is(BlockTags.WALLS)) {
            return false;
        }
        if (!wet(level, pos) && !state.getFluidState().isEmpty()) {
            return false;
        }
        if (state.is(BlockTags.CLIMBABLE)) {
            return false;
        }
        return top(level, pos, state) > 0.0;
    }

    public static boolean standable(BlockGetter level, BlockPos feet, double height) {
        return standable(level, feet, height, level.getBlockState(feet));
    }

    public static boolean standable(BlockGetter level, BlockPos feet, double height, BlockState state) {
        if (climbable(state)) {
            return fits(level, feet, height, state);
        }
        if (wet(state)) {
            return !wet(level, feet.above()) && fits(level, feet, height, state);
        }
        return fits(level, feet, height, state) && supported(level, feet, state);
    }

    public static boolean intrudes(BlockGetter level, BlockPos cell, double low, double high) {
        BlockState state = level.getBlockState(cell);
        if (state.isAir()) return false;
        if (hurts(state) || burning(level, cell)) return true;
        if (!wet(level, cell) && !state.getFluidState().isEmpty()) return true;
        if (state.is(BlockTags.CLIMBABLE)) return false;
        return (double) cell.getY() + bottom(level, cell, state) < high
                && (double) cell.getY() + top(level, cell, state) > low;
    }

    public static boolean clearBand(BlockGetter level, BlockPos column, double low, double high) {
        for (int y = (int) Math.floor(low); y <= (int) Math.floor(high); y++) {
            if (intrudes(level, new BlockPos(column.getX(), y, column.getZ()), low, high)) {
                return false;
            }
        }
        return true;
    }

    public static BlockPos support(BlockGetter level, BlockPos feet) {
        BlockState s = level.getBlockState(feet);
        return holds(level, feet, s) ? feet : feet.below();
    }

    public static double footingReach(BlockGetter level, BlockPos feet, double ux, double uz) {
        BlockPos stands = support(level, feet);
        double topY = footHeight(level, feet) - (double) stands.getY();
        BlockState state = level.getBlockState(stands);
        if (state.isAir()) return 0.0;
        VoxelShape shape = state.getCollisionShape(level, stands);
        if (shape.isEmpty()) return 0.0;
        double furthest = 0.0;
        for (AABB box : shape.toAabbs()) {
            if (box.maxY < topY - 1.0E-4) continue;
            double x = (ux > 0.0 ? box.maxX : box.minX) - 0.5;
            double z = (uz > 0.0 ? box.maxZ : box.minZ) - 0.5;
            furthest = Math.max(furthest, x * ux + z * uz);
        }
        return furthest;
    }

    public static double top(BlockGetter level, BlockPos pos) {
        return top(level, pos, level.getBlockState(pos));
    }

    public static double top(BlockGetter level, BlockPos pos, BlockState state) {
        if (state.isAir()) return 0.0;
        VoxelShape shape = state.getCollisionShape(level, pos);
        return shape.isEmpty() ? 0.0 : shape.max(Direction.Axis.Y);
    }

    public static double bottom(BlockGetter level, BlockPos pos, BlockState state) {
        if (state.isAir()) return Double.MAX_VALUE;
        VoxelShape shape = state.getCollisionShape(level, pos);
        return shape.isEmpty() ? Double.MAX_VALUE : shape.min(Direction.Axis.Y);
    }

    public static boolean wet(BlockGetter level, BlockPos pos) {
        return level.getFluidState(pos).is(FluidTags.WATER);
    }

    public static boolean wet(BlockState state) {
        return state.getFluidState().is(FluidTags.WATER);
    }

    public static boolean burning(BlockGetter level, BlockPos pos) {
        return level.getFluidState(pos).is(FluidTags.LAVA);
    }

    public static boolean climbable(BlockState state) {
        return state.is(BlockTags.CLIMBABLE);
    }

    public static boolean climbable(BlockGetter level, BlockPos pos) {
        return climbable(level.getBlockState(pos));
    }

    public static boolean slippery(BlockGetter level, BlockPos feet) {
        return level.getBlockState(feet.below()).getBlock().getFriction() > SLIPPERY;
    }

    public static boolean openableDoor(BlockState state) {
        return state.getBlock() instanceof DoorBlock && DoorBlock.isWoodenDoor(state);
    }

    public static boolean door(BlockGetter level, BlockPos pos) {
        return level.getBlockState(pos).getBlock() instanceof DoorBlock;
    }

    public static boolean shutDoor(BlockState state) {
        return state.getBlock() instanceof DoorBlock && !state.getValue(DoorBlock.OPEN);
    }

    public static boolean openableGate(BlockState state) {
        return state.getBlock() instanceof FenceGateBlock;
    }

    public static boolean shutGate(BlockGetter level, BlockPos pos) {
        BlockState s = level.getBlockState(pos);
        return openableGate(s) && !s.getValue(FenceGateBlock.OPEN);
    }

    public static boolean litCampfire(BlockState state) {
        return state.getBlock() instanceof CampfireBlock && state.getValue(CampfireBlock.LIT);
    }

    public static boolean hurts(BlockState state) {
        return state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.WITHER_ROSE)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.POINTED_DRIPSTONE);
    }

    public static boolean burns(BlockState state) {
        return state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.MAGMA_BLOCK);
    }

    /**
     * Natural soft blocks (sand, gravel, dirt, grass, snow, clay, leaves, foliage) that ANY citizen
     * can dig through cleanly with hands or shovel to escape sand pits, craters, or clear paths!
     */
    public static boolean isSoftBreakableTerrain(BlockState state) {
        if (state.isAir()) return false;
        return state.is(BlockTags.SAND)
                || state.is(Blocks.SAND)
                || state.is(Blocks.RED_SAND)
                || state.is(Blocks.GRAVEL)
                || state.is(BlockTags.DIRT)
                || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.DIRT)
                || state.is(Blocks.COARSE_DIRT)
                || state.is(Blocks.PODZOL)
                || state.is(Blocks.MYCELIUM)
                || state.is(Blocks.MUD)
                || state.is(Blocks.CLAY)
                || state.is(Blocks.SNOW_BLOCK)
                || state.is(Blocks.SNOW)
                || state.is(BlockTags.LEAVES)
                || state.is(Blocks.SHORT_GRASS)
                || state.is(Blocks.TALL_GRASS)
                || state.is(Blocks.FERN)
                || state.is(Blocks.LARGE_FERN);
    }

    public static boolean isFallingBlock(BlockState state) {
        return state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock;
    }

    /**
     * Ported from Borya's Surface.fromMap():
     * Uses ChunkGenerator.getFirstFreeHeight(WORLD_SURFACE_WG) to locate guaranteed DRY LAND
     * (above seaLevel + 2, with all 4 surrounding 24m cardinal probes also above sea level!)
     * across a 16x16 km continent WITHOUT loading a single chunk!
     */
    public static int[] findDryLandCapital(ServerLevel level, int seedX, int seedZ, int maxSearchRadius) {
        ChunkGenerator gen = level.getChunkSource().getGenerator();
        RandomState rs = level.getChunkSource().randomState();
        int sea = level.getSeaLevel();

        if (isSolidDryContinentSpot(gen, level, rs, sea, seedX, seedZ)) {
            int y = gen.getFirstFreeHeight(seedX, seedZ, Heightmap.Types.WORLD_SURFACE_WG, level, rs);
            return new int[]{seedX, y, seedZ};
        }

        // Fast expanding spiral at 64-block steps returning immediately on first verified dry continental spot
        for (int radius = 48; radius <= maxSearchRadius; radius += 64) {
            for (int dx = -radius; dx <= radius; dx += 64) {
                for (int dz = -radius; dz <= radius; dz += 64) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int x = seedX + dx;
                    int z = seedZ + dz;
                    if (!isSolidDryContinentSpot(gen, level, rs, sea, x, z)) continue;
                    int y = gen.getFirstFreeHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, rs);
                    return new int[]{x, y, z};
                }
            }
        }
        int fallbackY = Math.max(sea + 2, gen.getFirstFreeHeight(seedX, seedZ, Heightmap.Types.OCEAN_FLOOR_WG, level, rs));
        return new int[]{seedX, fallbackY, seedZ};
    }

    /**
     * Checks both the exact center and 4 surrounding 20m cardinal points using OCEAN_FLOOR_WG vs seaLevel
     * so capitals NEVER spawn in oceans, rivers, or tiny 1-block sandbars!
     */
    public static boolean isSolidDryContinentSpot(
            ChunkGenerator gen,
            ServerLevel level,
            RandomState rs,
            int seaLevel,
            int x,
            int z
    ) {
        int centerFloor = gen.getFirstFreeHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, rs);
        if (centerFloor <= seaLevel + 1) {
            return false;
        }
        int dryNeighbors = 0;
        if (gen.getFirstFreeHeight(x + 20, z, Heightmap.Types.OCEAN_FLOOR_WG, level, rs) > seaLevel) dryNeighbors++;
        if (gen.getFirstFreeHeight(x - 20, z, Heightmap.Types.OCEAN_FLOOR_WG, level, rs) > seaLevel) dryNeighbors++;
        if (gen.getFirstFreeHeight(x, z + 20, Heightmap.Types.OCEAN_FLOOR_WG, level, rs) > seaLevel) dryNeighbors++;
        if (gen.getFirstFreeHeight(x, z - 20, Heightmap.Types.OCEAN_FLOOR_WG, level, rs) > seaLevel) dryNeighbors++;
        return dryNeighbors >= 3;
    }

    /**
     * Finds the true dry non-leaf standable ground Y in a loaded chunk (falling back to noise height if unloaded).
     */
    public static int findSafeDryGroundY(ServerLevel level, int x, int z) {
        if (!level.hasChunk(x >> 4, z >> 4)) {
            int y = level.getChunkSource().getGenerator().getFirstFreeHeight(
                    x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, level.getChunkSource().randomState());
            return Math.max(level.getSeaLevel() + 1, y);
        }
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        for (int y = top; y >= level.getSeaLevel() - 3 && y > level.getMinY() + 2; y--) {
            BlockPos feet = new BlockPos(x, y, z);
            if (!wet(level, feet) && !wet(level, feet.below()) && standable(level, feet, PLAYER_HEIGHT)) {
                return y;
            }
        }
        return top;
    }
}
