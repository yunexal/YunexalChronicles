package com.yunexal.chronicles.server.navigation;

import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Borya-Ported Baritone-Analog Asynchronous 3D Voxel A* Router (adapted from Borya Router.java + Moves.java).
 *
 * Runs off-thread on Java 21 Virtual Threads over LockFreeChunkSnapshot (BlockGetter):
 *  - Exact VoxelShape footHeight, headroom, and dual-shoulder diagonal clearance,
 *  - Exact Minecraft parabolic jump/fall tick physics (riseTicks(1.2521), fallTicks, swept corridor()),
 *  - Water entry toll (avoids unnecessary swimming, supports SWIM & STEP_OUT shore exit),
 *  - Banned-edge memory (Set<BoryaMove.Leap> avoid) so stuck obstacles are bypassed automatically,
 *  - Tick-calibrated movement costs matching Borya's WalkerEntity physics!
 */
public final class BaritoneServerPathfinder {
    public static final int MAX_ASTAR_NODES = 4_000;
    public static final double WALK_COST = 4.63;       // ~4.317 blocks/s => ~4.63 ticks/block
    public static final double DIAGONAL_COST = 6.55;   // sqrt(2) * 4.63
    public static final double JUMP_HEIGHT = 1.2521;
    public static final double STEP_HEIGHT = 0.60;
    public static final double MAX_FALL = 3.0;
    public static final double SWIM_COST = 8.5;
    public static final double WATER_ENTRY_TOLL = 32.0;
    public static final double PLACE_COST = 20.0;

    private static final Direction[] HORIZONTALS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    private static final int[][] DIAGONALS = {
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    @FunctionalInterface
    public interface BlockProtectedCheck {
        boolean isProtected(int x, int y, int z);
    }

    public record AgentToolCapabilities(
            float bestPickaxeDestroyMultiplier,
            float bestShovelDestroyMultiplier,
            float bestAxeDestroyMultiplier,
            int disposableScaffoldBlocks,
            boolean hasWaterBucket,
            boolean allowSoftDigging,
            boolean allowMining,
            boolean allowScaffolding,
            BlockProtectedCheck protectedCheck
    ) {
        public static AgentToolCapabilities inspect(ChronicleBotEntity bot, boolean allowMining, boolean allowScaffolding) {
            return inspect(bot, true, allowMining, allowScaffolding, null);
        }

        public static AgentToolCapabilities inspect(
                ChronicleBotEntity bot,
                boolean allowSoftDigging,
                boolean allowMining,
                boolean allowScaffolding,
                BlockProtectedCheck protectedCheck
        ) {
            float bestPick = 1.0f;
            float bestShovel = 1.0f;
            float bestAxe = 1.0f;
            int blocks = 0;
            boolean water = false;
            var inv = bot.getInventory();
            var stoneState = Blocks.STONE.defaultBlockState();
            var sandState = Blocks.SAND.defaultBlockState();
            var logState = Blocks.OAK_LOG.defaultBlockState();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (stack.isEmpty()) continue;
                bestPick = Math.max(bestPick, stack.getDestroySpeed(stoneState));
                bestShovel = Math.max(bestShovel, stack.getDestroySpeed(sandState));
                bestAxe = Math.max(bestAxe, stack.getDestroySpeed(logState));
                if (stack.is(Items.COBBLESTONE) || stack.is(Items.DIRT) || stack.is(Items.COBBLED_DEEPSLATE)
                        || stack.is(Items.OAK_PLANKS) || stack.is(Items.SPRUCE_PLANKS)
                        || stack.is(Items.BIRCH_PLANKS) || stack.is(Items.SAND) || stack.is(Items.GRAVEL)) {
                    blocks += stack.getCount();
                }
                if (stack.is(Items.WATER_BUCKET)) {
                    water = true;
                }
            }
            return new AgentToolCapabilities(
                    bestPick, bestShovel, bestAxe, blocks, water,
                    allowSoftDigging, allowMining, allowScaffolding, protectedCheck
            );
        }

        boolean canDigBlock(BlockGetter level, BlockPos pos, BlockState state) {
            if (state.isAir() || state.canBeReplaced()) return true;
            if (protectedCheck != null && protectedCheck.isProtected(pos.getX(), pos.getY(), pos.getZ())) {
                return false;
            }
            if (state.getDestroySpeed(level, pos) < 0.0f) return false;
            if (!state.getFluidState().isEmpty() || BoryaTerrain.hurts(state) || BoryaTerrain.burns(state)) {
                return false;
            }
            if (BoryaTerrain.isSoftBreakableTerrain(state)) {
                return allowSoftDigging;
            }
            if (state.is(net.minecraft.tags.BlockTags.LOGS) && bestAxeDestroyMultiplier > 1.0f) {
                return allowSoftDigging;
            }
            return allowMining;
        }
    }

    private final ExecutorService virtualPathWorkers = Executors.newVirtualThreadPerTaskExecutor();

    public CompletableFuture<BoryaRoute> computeRouteAsync(
            LockFreeChunkSnapshot snapshot,
            BlockPos start,
            BlockPos goal,
            AgentToolCapabilities caps,
            Set<BoryaMove.Leap> avoid
    ) {
        return CompletableFuture.supplyAsync(
                () -> solveRoute(snapshot, start, goal, caps, avoid != null ? avoid : Set.of()),
                virtualPathWorkers
        );
    }

    public BoryaRoute solveRoute(
            BlockGetter level,
            BlockPos start,
            BlockPos goal,
            AgentToolCapabilities caps,
            Set<BoryaMove.Leap> avoid
    ) {
        if (start.equals(goal)) {
            return BoryaRoute.NONE;
        }

        long startKey = start.asLong();
        long goalKey = goal.asLong();

        Long2DoubleOpenHashMap bestG = new Long2DoubleOpenHashMap(1024);
        bestG.defaultReturnValue(Double.POSITIVE_INFINITY);
        Long2DoubleOpenHashMap fScore = new Long2DoubleOpenHashMap(1024);
        fScore.defaultReturnValue(Double.POSITIVE_INFINITY);
        Long2ObjectOpenHashMap<BoryaMove> cameFrom = new Long2ObjectOpenHashMap<>(1024);
        LongOpenHashSet closed = new LongOpenHashSet(1024);

        LongHeapPriorityQueue open = new LongHeapPriorityQueue(256,
                (a, b) -> Double.compare(fScore.get(a), fScore.get(b)));

        bestG.put(startKey, 0.0);
        fScore.put(startKey, heuristic(start, goal));
        open.enqueue(startKey);

        long closestKey = startKey;
        double closestDist = heuristic(start, goal);
        List<BoryaMove> scratchMoves = new ArrayList<>(20);
        int visited = 0;

        while (!open.isEmpty() && visited < MAX_ASTAR_NODES) {
            long curKey = open.dequeueLong();
            if (!closed.add(curKey)) {
                continue;
            }
            visited++;

            BlockPos curPos = BlockPos.of(curKey);
            if (curKey == goalKey || curPos.distSqr(goal) <= 2.25) {
                return reconstruct(cameFrom, startKey, curKey, true, visited);
            }

            double hCur = heuristic(curPos, goal);
            if (hCur < closestDist && !BoryaTerrain.wet(level, curPos)) {
                closestDist = hCur;
                closestKey = curKey;
            }

            double paid = bestG.get(curKey);
            scratchMoves.clear();
            generateMovesFrom(level, curPos, goal, caps, scratchMoves);

            for (int i = 0; i < scratchMoves.size(); i++) {
                BoryaMove move = scratchMoves.get(i);
                if (!avoid.isEmpty() && avoid.contains(move.asLeap())) {
                    continue;
                }
                long nextKey = move.to().asLong();
                if (closed.contains(nextKey)) {
                    continue;
                }
                double tentativeG = paid + move.cost();
                if (tentativeG < bestG.get(nextKey)) {
                    bestG.put(nextKey, tentativeG);
                    cameFrom.put(nextKey, move);
                    // Borya weighted greedy pull (1.25x) speeds convergence across rough natural terrain!
                    fScore.put(nextKey, tentativeG + heuristic(move.to(), goal) * 1.25);
                    open.enqueue(nextKey);
                }
            }
        }

        if (closestKey != startKey) {
            return reconstruct(cameFrom, startKey, closestKey, false, visited);
        }
        return BoryaRoute.NONE;
    }

    /**
     * Ported directly from Borya Moves.from():
     * Generates physically verified WALK, DIAGONAL, ASCEND, DESCEND, JUMP, DROP, DOOR, SWIM,
     * STEP_OUT, LADDER, BRIDGE, PILLAR, and DIG transitions.
     */
    private static void generateMovesFrom(
            BlockGetter level,
            BlockPos at,
            BlockPos goal,
            AgentToolCapabilities caps,
            List<BoryaMove> out
    ) {
        double fromFloor = BoryaTerrain.footHeight(level, at);
        boolean hereWet = BoryaTerrain.wet(level, at);

        // 1. Cardinal transitions: WALK, ASCEND, DESCEND, DOOR, SWIM, STEP_OUT, DIG, BRIDGE
        for (Direction side : HORIZONTALS) {
            BlockPos ahead = at.relative(side);

            // Doors & Fence Gates
            if (BoryaTerrain.door(level, ahead) || BoryaTerrain.shutGate(level, ahead)) {
                BlockState doorState = level.getBlockState(ahead);
                if (BoryaTerrain.openableDoor(doorState) || BoryaTerrain.openableGate(doorState)) {
                    if (BoryaTerrain.supported(level, ahead) && BoryaTerrain.enters(level, ahead, ahead.getY() + BoryaTerrain.PLAYER_HEIGHT, doorState)) {
                        out.add(new BoryaMove(at, ahead, WALK_COST + 6.0, BoryaMove.Kind.DOOR));
                        continue;
                    }
                }
            }

            // Same-level WALK or SWIM
            if (BoryaTerrain.standable(level, ahead, BoryaTerrain.PLAYER_HEIGHT) && hasHeadroom(level, at, ahead)) {
                double toFloor = BoryaTerrain.footHeight(level, ahead);
                double rise = toFloor - fromFloor;
                boolean toWet = BoryaTerrain.wet(level, ahead);
                if (rise <= JUMP_HEIGHT) {
                    if (hereWet || toWet) {
                        double toll = (!hereWet && toWet) ? WATER_ENTRY_TOLL : 0.0;
                        BoryaMove.Kind k = (hereWet && !toWet && rise > 0.25) ? BoryaMove.Kind.STEP_OUT : BoryaMove.Kind.SWIM;
                        out.add(new BoryaMove(at, ahead, SWIM_COST + toll, k));
                    } else {
                        BoryaMove.Kind k = (rise > STEP_HEIGHT) ? BoryaMove.Kind.ASCEND
                                : (rise < -STEP_HEIGHT ? BoryaMove.Kind.DESCEND : BoryaMove.Kind.WALK);
                        double extra = (k == BoryaMove.Kind.ASCEND) ? 2.2 : 0.0;
                        out.add(new BoryaMove(at, ahead, WALK_COST + extra, k));
                    }
                    continue;
                }
            }

            // Step UP (+1Y): ASCEND (exact Borya headroom check above BOTH `at` and `up`!)
            BlockPos up = ahead.above();
            if (BoryaTerrain.standable(level, up, BoryaTerrain.PLAYER_HEIGHT)
                    && BoryaTerrain.fits(level, at.above(), BoryaTerrain.PLAYER_HEIGHT)
                    && hasHeadroom(level, at, up)) {
                double rise = BoryaTerrain.footHeight(level, up) - fromFloor;
                if (rise <= JUMP_HEIGHT) {
                    boolean toWet = BoryaTerrain.wet(level, up);
                    double toll = (!hereWet && toWet) ? WATER_ENTRY_TOLL : 0.0;
                    BoryaMove.Kind kind = hereWet && !toWet ? BoryaMove.Kind.STEP_OUT : BoryaMove.Kind.ASCEND;
                    out.add(new BoryaMove(at, up, WALK_COST + 2.8 + toll, kind));
                    continue;
                }
            }

            // Controlled DESCEND (-1..-3Y, or up to -12Y into water / with Water Bucket MLG)
            if (BoryaTerrain.fits(level, ahead, BoryaTerrain.PLAYER_HEIGHT)) {
                int maxDrop = caps.hasWaterBucket() ? 10 : (int) MAX_FALL;
                for (int drop = 1; drop <= maxDrop; drop++) {
                    BlockPos below = ahead.below(drop);
                    BlockState bs = level.getBlockState(below);
                    if (BoryaTerrain.burning(level, below) || BoryaTerrain.hurts(bs)) {
                        break;
                    }
                    if (BoryaTerrain.standable(level, below, BoryaTerrain.PLAYER_HEIGHT, bs)) {
                        boolean wetLand = BoryaTerrain.wet(bs);
                        if (drop > MAX_FALL && !wetLand && !caps.hasWaterBucket()) {
                            break;
                        }
                        if (hasHeadroom(level, at, below)) {
                            double cost = WALK_COST + drop * 1.35 + ((!hereWet && wetLand) ? WATER_ENTRY_TOLL : 0.0);
                            out.add(new BoryaMove(at, below, cost, drop > 2 ? BoryaMove.Kind.DROP : BoryaMove.Kind.DESCEND));
                        }
                        break;
                    }
                    if (!BoryaTerrain.passable(level, below, bs)) {
                        break;
                    }
                }

                // BRIDGE across genuine air gap if scaffolding allowed
                if (caps.allowScaffolding() && caps.disposableScaffoldBlocks() > 0
                        && level.getBlockState(ahead.below()).isAir() && !hereWet) {
                    out.add(new BoryaMove(at, ahead, WALK_COST + PLACE_COST, BoryaMove.Kind.BRIDGE));
                }
            } else {
                // Same-level DIG (sand, dirt, gravel, leaves for all citizens; stone/sandstone for Miners!)
                if ((caps.allowSoftDigging() || caps.allowMining())
                        && BoryaTerrain.holds(level, ahead.below(), level.getBlockState(ahead.below()))) {
                    BlockState s0 = level.getBlockState(ahead);
                    BlockState s1 = level.getBlockState(ahead.above());
                    if (caps.canDigBlock(level, ahead, s0) && caps.canDigBlock(level, ahead.above(), s1)) {
                        double digCost = computeDigCost(level, ahead, caps);
                        if (Double.isFinite(digCost)) {
                            List<BlockPos> toBreak = new ArrayList<>(2);
                            if (!s0.isAir() && !BoryaTerrain.passable(level, ahead, s0)) toBreak.add(ahead);
                            if (!s1.isAir() && !BoryaTerrain.passable(level, ahead.above(), s1)) toBreak.add(ahead.above());
                            if (!toBreak.isEmpty()) {
                                out.add(new BoryaMove(at, ahead, WALK_COST + digCost + 6.0, BoryaMove.Kind.DIG, toBreak));
                            }
                        }
                    }
                }
                // Stepped-Upward DIG (breaks ahead.above() + ahead.above(2) to climb OUT of sand pits & craters!)
                BlockPos stepUp = ahead.above();
                BlockState floorAhead = level.getBlockState(ahead);
                if ((caps.allowSoftDigging() || caps.allowMining())
                        && BoryaTerrain.holds(level, ahead, floorAhead)
                        && !BoryaTerrain.wet(level, stepUp)) {
                    BlockState u1 = level.getBlockState(stepUp);
                    BlockState u2 = level.getBlockState(stepUp.above());
                    BlockState aboveHead = level.getBlockState(at.above(2));
                    if (caps.canDigBlock(level, stepUp, u1)
                            && caps.canDigBlock(level, stepUp.above(), u2)
                            && BoryaTerrain.passable(level, at.above(), level.getBlockState(at.above()))
                            && (BoryaTerrain.passable(level, at.above(2), aboveHead) || caps.canDigBlock(level, at.above(2), aboveHead))) {
                        double digCost = computeStepUpDigCost(level, at, stepUp, caps);
                        if (Double.isFinite(digCost)) {
                            List<BlockPos> toBreak = new ArrayList<>(3);
                            if (!aboveHead.isAir() && !BoryaTerrain.passable(level, at.above(2), aboveHead)) toBreak.add(at.above(2));
                            if (!u1.isAir() && !BoryaTerrain.passable(level, stepUp, u1)) toBreak.add(stepUp);
                            if (!u2.isAir() && !BoryaTerrain.passable(level, stepUp.above(), u2)) toBreak.add(stepUp.above());
                            if (!toBreak.isEmpty()) {
                                out.add(new BoryaMove(at, stepUp, WALK_COST + digCost + 10.0, BoryaMove.Kind.DIG, toBreak));
                            }
                        }
                    }
                }
            }
        }

        // 2. Smooth DIAGONALS (Borya strict dual-shoulder VoxelShape clearance prevents corner-snagging!)
        for (int[] d : DIAGONALS) {
            BlockPos diag = at.offset(d[0], 0, d[1]);
            BlockPos sideA = at.offset(d[0], 0, 0);
            BlockPos sideB = at.offset(0, 0, d[1]);

            if (BoryaTerrain.standable(level, diag, BoryaTerrain.PLAYER_HEIGHT)
                    && !BoryaTerrain.wet(level, diag)
                    && BoryaTerrain.fits(level, sideA, BoryaTerrain.PLAYER_HEIGHT)
                    && BoryaTerrain.fits(level, sideB, BoryaTerrain.PLAYER_HEIGHT)
                    && hasHeadroom(level, at, diag)) {
                double rise = BoryaTerrain.footHeight(level, diag) - fromFloor;
                if (Math.abs(rise) <= STEP_HEIGHT) {
                    out.add(new BoryaMove(at, diag, DIAGONAL_COST, BoryaMove.Kind.DIAGONAL));
                }
            }
        }

        // 3. Parabolic Parkour JUMPS across 2-to-3 block gaps (Borya's exact jumpTicks & corridor check!)
        if (!hereWet && !BoryaTerrain.climbable(level, at) && !BoryaTerrain.slippery(level, at)) {
            for (Direction side : HORIZONTALS) {
                BlockPos gapCell = at.relative(side);
                if (!level.getBlockState(gapCell.below()).isAir() && !BoryaTerrain.wet(level, gapCell.below())) {
                    continue; // Only evaluate parkour when there is an actual gap or ditch!
                }
                for (int dist = 2; dist <= 3; dist++) {
                    for (int dy = 1; dy >= -1; dy--) {
                        BlockPos land = at.relative(side, dist).above(dy);
                        if (!BoryaTerrain.standable(level, land, BoryaTerrain.PLAYER_HEIGHT) || BoryaTerrain.wet(level, land)) {
                            continue;
                        }
                        double rise = BoryaTerrain.footHeight(level, land) - fromFloor;
                        if (rise > JUMP_HEIGHT) continue;
                        double airTicks = jumpTicks(rise);
                        double maxReach = 0.275 * airTicks + 0.65;
                        if (dist > maxReach) continue;
                        if (isJumpCorridorClear(level, at, land, fromFloor)) {
                            out.add(new BoryaMove(at, land, airTicks + 4.5, BoryaMove.Kind.JUMP));
                            break;
                        }
                    }
                }
            }
        }

        // 4. Vertical SWIM / LADDER / PILLAR
        if (hereWet) {
            BlockPos up = at.above();
            if (BoryaTerrain.wet(level, up) && BoryaTerrain.fits(level, up, BoryaTerrain.PLAYER_HEIGHT)) {
                out.add(new BoryaMove(at, up, 8.43, BoryaMove.Kind.SWIM));
            }
        }
        if (BoryaTerrain.climbable(level, at)) {
            BlockPos up = at.above();
            if (BoryaTerrain.climbable(level, up) && BoryaTerrain.fits(level, up, BoryaTerrain.PLAYER_HEIGHT)) {
                out.add(new BoryaMove(at, up, 8.5, BoryaMove.Kind.LADDER));
            }
            BlockPos down = at.below();
            if ((BoryaTerrain.climbable(level, down) || BoryaTerrain.standable(level, down, BoryaTerrain.PLAYER_HEIGHT))
                    && BoryaTerrain.fits(level, down, BoryaTerrain.PLAYER_HEIGHT)) {
                out.add(new BoryaMove(at, down, 6.67, BoryaMove.Kind.LADDER));
            }
        } else if ((caps.allowScaffolding() || goal.getY() > at.getY() + 2)
                && caps.disposableScaffoldBlocks() >= 1 && !hereWet
                && goal.getY() > at.getY() + 1
                && BoryaTerrain.passable(level, at.above(2))) {
            out.add(new BoryaMove(at, at.above(), PLACE_COST + 10.0, BoryaMove.Kind.PILLAR));
        }
    }

    /**
     * Exact Borya headroom check between `from` and `to`: verifies continuous clearBand from
     * max(fromFloor, toFloor) up to max(fromFloor, toFloor) + PLAYER_HEIGHT!
     */
    private static boolean hasHeadroom(BlockGetter level, BlockPos from, BlockPos to) {
        double low = Math.max(BoryaTerrain.footHeight(level, from), BoryaTerrain.footHeight(level, to));
        double high = low + BoryaTerrain.PLAYER_HEIGHT;
        return BoryaTerrain.clearBand(level, from, low, high) && BoryaTerrain.clearBand(level, to, low, high);
    }

    /**
     * Swept-AABB jump corridor clearance ported from Borya Moves.corridor().
     */
    private static boolean isJumpCorridorClear(BlockGetter level, BlockPos at, BlockPos land, double takeoffY) {
        double fx = at.getX() + 0.5;
        double fz = at.getZ() + 0.5;
        double dx = (land.getX() + 0.5) - fx;
        double dz = (land.getZ() + 0.5) - fz;
        int steps = Math.max(2, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz) / 0.35));
        double topY = takeoffY + BoryaTerrain.PLAYER_HEIGHT + 1.15;
        for (int i = 1; i < steps; i++) {
            double t = (double) i / (double) steps;
            int bx = (int) Math.floor(fx + dx * t);
            int bz = (int) Math.floor(fz + dz * t);
            if (!BoryaTerrain.clearBand(level, new BlockPos(bx, at.getY(), bz), takeoffY + 0.1, topY)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Exact Minecraft tick physics ported from Borya Moves.jumpTicks() / riseTicks() / fallTicks().
     */
    public static double jumpTicks(double rise) {
        return riseTicks(JUMP_HEIGHT) + fallTicks(Math.max(0.0, JUMP_HEIGHT - rise));
    }

    public static double riseTicks(double blocks) {
        if (blocks <= 0.0) return 0.0;
        double left = blocks;
        for (int ticks = 1; ticks <= 20; ticks++) {
            double perTick = -3.92 + 4.34 * Math.pow(0.98, ticks - 1);
            if (perTick <= 0.0) return ticks - 1;
            if (left <= perTick) return (ticks - 1) + left / perTick;
            left -= perTick;
        }
        return 20.0;
    }

    public static double fallTicks(double drop) {
        if (drop <= 0.0) return 0.0;
        double y = drop;
        double vy = 0.0;
        for (int t = 1; t <= 60; t++) {
            vy = (vy - 0.08) * 0.98;
            y += vy;
            if (y <= 0.0) return t;
        }
        return 60.0;
    }

    private static double computeDigCost(BlockGetter level, BlockPos feet, AgentToolCapabilities caps) {
        BlockState b0 = level.getBlockState(feet);
        BlockState b1 = level.getBlockState(feet.above());
        double c0 = blockBreakTicks(level, feet, b0, caps);
        double c1 = blockBreakTicks(level, feet.above(), b1, caps);
        if (!Double.isFinite(c0) || !Double.isFinite(c1)) return Double.POSITIVE_INFINITY;
        for (Direction d : Direction.values()) {
            if (BoryaTerrain.burning(level, feet.relative(d)) || BoryaTerrain.wet(level, feet.relative(d))) {
                return Double.POSITIVE_INFINITY;
            }
        }
        return c0 + c1;
    }

    private static double computeStepUpDigCost(BlockGetter level, BlockPos at, BlockPos stepUp, AgentToolCapabilities caps) {
        double c0 = blockBreakTicks(level, at.above(2), level.getBlockState(at.above(2)), caps);
        double c1 = blockBreakTicks(level, stepUp, level.getBlockState(stepUp), caps);
        double c2 = blockBreakTicks(level, stepUp.above(), level.getBlockState(stepUp.above()), caps);
        if (!Double.isFinite(c0) || !Double.isFinite(c1) || !Double.isFinite(c2)) return Double.POSITIVE_INFINITY;
        for (Direction d : Direction.values()) {
            if (BoryaTerrain.burning(level, stepUp.relative(d)) || BoryaTerrain.wet(level, stepUp.relative(d))) {
                return Double.POSITIVE_INFINITY;
            }
        }
        return c0 + c1 + c2;
    }

    private static double blockBreakTicks(BlockGetter level, BlockPos pos, BlockState s, AgentToolCapabilities caps) {
        if (s.isAir() || BoryaTerrain.passable(level, pos, s)) return 0.0;
        float hardness = s.getDestroySpeed(level, pos);
        if (hardness < 0.0f || hardness > 30.0f) return Double.POSITIVE_INFINITY;
        float toolSpeed = BoryaTerrain.isSoftBreakableTerrain(s)
                ? caps.bestShovelDestroyMultiplier()
                : (s.is(net.minecraft.tags.BlockTags.LOGS) ? caps.bestAxeDestroyMultiplier() : caps.bestPickaxeDestroyMultiplier());
        return Math.max(4.0, (hardness * 24.0) / Math.max(1.0f, toolSpeed));
    }

    private static double heuristic(BlockPos from, BlockPos to) {
        double dx = from.getX() - to.getX();
        double dy = from.getY() - to.getY();
        double dz = from.getZ() - to.getZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz) * WALK_COST;
    }

    private static BoryaRoute reconstruct(
            Long2ObjectOpenHashMap<BoryaMove> cameFrom,
            long startKey,
            long endKey,
            boolean reached,
            int visited
    ) {
        List<BoryaMove> list = new ArrayList<>(48);
        long cur = endKey;
        while (cur != startKey) {
            BoryaMove move = cameFrom.get(cur);
            if (move == null) {
                return BoryaRoute.NONE;
            }
            list.add(move);
            cur = move.from().asLong();
        }
        Collections.reverse(list);
        return new BoryaRoute(list, reached, visited);
    }

    public void shutdown() {
        virtualPathWorkers.shutdownNow();
    }
}
