package com.yunexal.chronicles.server.survival;

import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.navigation.BoryaTerrain;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Ported from Borya (mcfriend) Breaking.java + Escape.java + Terrain.leaky + Тушится + Замурован:
 *  - Exact vanilla block breaking time calculation (30.0 vs 100.0 divisor, tool speed, !onGround 5x air penalty),
 *  - Fluid/lava/falling-gravel leak safety guard before mining underground tunnels,
 *  - Reactive fire extinguishing (sprint into nearest water within 12m when burning),
 *  - Lava/campfire/magma/cactus immediate hazard step-out,
 *  - Full pit/sand-crater self-rescue: detects 1x1 holes AND 2x2/3x3 enclosed natural pits (never inside
 *    roofed artificial houses!) and breaks soft terrain (sand, red sand, gravel, dirt, grass, leaves) top-down
 *    or pillars out with gathered blocks while immediately picking up dropped items!
 */
public final class BoryaBreakingAndEscape {
    private static final double WITH_TOOL_DIVISOR = 30.0;
    private static final double WITHOUT_TOOL_DIVISOR = 100.0;

    public static final class EscapeBreakState {
        public BlockPos breakingPos;
        public int progressTicks;
    }

    private BoryaBreakingAndEscape() {
    }

    /**
     * Exact vanilla Minecraft block break duration in ticks (ported from Borya Breaking.ticks()).
     */
    public static int computeVanillaBreakTicks(
            BlockGetter level,
            BlockPos pos,
            BlockState state,
            ItemStack tool,
            boolean onGround
    ) {
        if (state.isAir()) return 0;
        float hardness = state.getDestroySpeed(level, pos);
        if (hardness < 0.0f) return Integer.MAX_VALUE;
        if (hardness == 0.0f) return 1;

        double speed = tool.isEmpty() ? 1.0 : tool.getDestroySpeed(state);
        if (!onGround) {
            speed /= 5.0;
        }
        if (speed <= 0.0) return Integer.MAX_VALUE;

        boolean correctTool = !state.requiresCorrectToolForDrops()
                || (!tool.isEmpty() && tool.isCorrectToolForDrops(state));
        double divisor = correctTool ? WITH_TOOL_DIVISOR : WITHOUT_TOOL_DIVISOR;
        return Math.max(2, (int) Math.ceil((hardness * divisor) / speed));
    }

    /**
     * Ported from Borya Terrain.leaky():
     * Returns true if breaking `pos` would unleash lava, water, or an overhead falling sand/gravel column!
     */
    public static boolean isLeakyToFluidOrGravity(BlockGetter level, BlockPos pos) {
        BlockState here = level.getBlockState(pos);
        if (here.is(Blocks.BEDROCK) || here.is(Blocks.SPAWNER) || here.is(Blocks.OBSIDIAN)) {
            return true;
        }
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (!level.getFluidState(pos.relative(side)).isEmpty()) {
                return true;
            }
        }
        BlockPos up = pos.above();
        for (int i = 0; i < 4; i++) {
            BlockState upState = level.getBlockState(up);
            if (!upState.getFluidState().isEmpty()) {
                return true;
            }
            if (upState.getBlock() instanceof FallingBlock) {
                return true;
            }
            if (!upState.isAir()) {
                break;
            }
            up = up.above();
        }
        return false;
    }

    /**
     * Immediately lets the citizen pick up items they just broke before moving on to the next step.
     */
    public static void collectNearbyDrops(ChronicleBotEntity bot, ServerLevel level, BlockPos center, double radius) {
        AABB box = new AABB(center).inflate(radius);
        List<ItemEntity> drops = level.getEntitiesOfClass(ItemEntity.class, box, ItemEntity::isAlive);
        for (ItemEntity item : drops) {
            item.setNoPickUpDelay();
            item.playerTouch(bot);
        }
    }

    public static void selectBestToolFor(ChronicleBotEntity bot, BlockState state) {
        var inv = bot.getInventory();
        int bestSlot = inv.selected;
        float bestSpeed = inv.getSelected().getDestroySpeed(state);
        for (int i = 0; i < 9; i++) {
            float s = inv.getItem(i).getDestroySpeed(state);
            if (s > bestSpeed) {
                bestSpeed = s;
                bestSlot = i;
            }
        }
        inv.selected = bestSlot;
    }

    /**
     * Emergency Survival Reflexes (ported from Borya Escape + Тушится + Замурован):
     * Returns true if an emergency survival reflex took control of the bot this tick.
     */
    public static boolean tickEmergencySurvivalReflex(
            ChronicleBotEntity bot,
            ServerLevel level,
            UrbanEconomyAndProfessionsEngine economy,
            EscapeBreakState escState,
            boolean insideShelterBurrow
    ) {
        BlockPos feet = bot.blockPosition();

        // 1. Standing inside lava, fire, magma, campfire, cactus, or sweet berry bush -> step out immediately!
        if (isHazardCell(level, feet) || isHazardCell(level, feet.below())) {
            resetEscapeBreak(level, bot, escState);
            BlockPos safest = findSafestAdjacentDryCell(level, feet);
            if (safest != null) {
                steerDirect(bot, safest.getX() + 0.5, safest.getZ() + 0.5, true, true);
                return true;
            }
            bot.applySimulatedInputs(1.0f, 0.0f, true, true, false);
            return true;
        }

        // 2. Caught on fire (Тушится): rush into nearest water source within 12 blocks!
        if (bot.isOnFire() && !bot.isInWater()) {
            BlockPos water = findNearestWater(level, feet, 12);
            if (water != null) {
                steerDirect(bot, water.getX() + 0.5, water.getZ() + 0.5, bot.horizontalCollision && bot.onGround(), true);
                return true;
            }
        }

        // 3. Suffocating inside a non-artificial solid block (e.g. falling sand/gravel!) -> break immediately!
        BlockState headState = level.getBlockState(feet.above());
        if (!headState.isAir()
                && !BoryaTerrain.passable(level, feet.above(), headState)
                && headState.getDestroySpeed(level, feet.above()) >= 0.0f
                && (economy == null || !economy.isArtificialBlock(feet.above()))) {
            return advanceTimedBreak(bot, level, escState, feet.above(), true);
        }

        // 4. Enclosed natural pit / sand-crater self-rescue (SKIP if inside intentional shelter/burrow or roofed house!)
        if (!insideShelterBurrow && bot.onGround() && !bot.isInWater()
                && !BoryaNightShelterAndBurrow.isInsideEnclosedRoofedShelter(level, feet)
                && isTrappedInNaturalPit(level, feet)) {
            // Option A: Carve a soft 2-high stepped exit into surrounding sand/dirt/gravel/leaves (top-down for falling sand!)
            BlockPos wallBreak = findBestPitEscapeWallBreak(level, feet, economy, escState.breakingPos);
            if (wallBreak != null) {
                if (bot.blockPosition().distManhattan(wallBreak) > 3) {
                    resetEscapeBreak(level, bot, escState);
                    steerDirect(bot, wallBreak.getX() + 0.5, wallBreak.getZ() + 0.5, bot.horizontalCollision && bot.onGround(), false);
                    return true;
                }
                return advanceTimedBreak(bot, level, escState, wallBreak, false);
            }
            // Option B: Pillar up straight toward open sky if holding dirt/sand/cobble/planks!
            BlockPos aboveHead = feet.above(2);
            if (BoryaTerrain.passable(level, aboveHead)) {
                ItemStack scaffold = takeAnyScaffoldBlock(bot);
                if (!scaffold.isEmpty()) {
                    if (bot.getY() >= feet.getY() + 0.30) {
                        level.setBlock(feet, scaffoldBlockFor(scaffold).defaultBlockState(), 3);
                        bot.swing(InteractionHand.MAIN_HAND, true);
                    }
                    bot.applySimulatedInputs(0.0f, 0.0f, true, false, false);
                    return true;
                }
            }
        }

        resetEscapeBreak(level, bot, escState);
        return false;
    }

    private static boolean advanceTimedBreak(
            ChronicleBotEntity bot,
            ServerLevel level,
            EscapeBreakState st,
            BlockPos target,
            boolean jumpWhileBreaking
    ) {
        if (!target.equals(st.breakingPos)) {
            resetEscapeBreak(level, bot, st);
            st.breakingPos = target.immutable();
            st.progressTicks = 0;
        }
        BlockState bs = level.getBlockState(target);
        if (bs.isAir() || BoryaTerrain.passable(level, target, bs)) {
            resetEscapeBreak(level, bot, st);
            return false;
        }
        selectBestToolFor(bot, bs);
        double dx = (target.getX() + 0.5) - bot.getX();
        double dy = (target.getY() + 0.5) - bot.getEyeY();
        double dz = (target.getZ() + 0.5) - bot.getZ();
        float yaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-dx, dz)));
        float pitch = Mth.clamp((float) (-Math.toDegrees(Math.atan2(dy, Math.max(0.1, Math.hypot(dx, dz))))), -85.0f, 85.0f);
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);
        bot.setXRot(pitch);
        bot.applySimulatedInputs(0.0f, 0.0f, jumpWhileBreaking, false, false);
        bot.swing(InteractionHand.MAIN_HAND, true);

        int required = Math.min(48, computeVanillaBreakTicks(level, target, bs, bot.getMainHandItem(), bot.onGround()));
        st.progressTicks++;
        int stage = Math.min(9, (st.progressTicks * 9) / Math.max(1, required));
        level.destroyBlockProgress(bot.getId(), target, stage);
        if (st.progressTicks >= required) {
            level.destroyBlock(target, true, bot);
            level.destroyBlockProgress(bot.getId(), target, -1);
            collectNearbyDrops(bot, level, target, 2.8);
            st.breakingPos = null;
            st.progressTicks = 0;
        }
        return true;
    }

    private static void resetEscapeBreak(ServerLevel level, ChronicleBotEntity bot, EscapeBreakState st) {
        if (st.breakingPos != null) {
            level.destroyBlockProgress(bot.getId(), st.breakingPos, -1);
            st.breakingPos = null;
            st.progressTicks = 0;
        }
    }

    /**
     * Checks whether the bot cannot step up or walk out of their current pocket within 16 walkable cells
     * (catches 1x1 pits, 2x2 sand sinkholes, deep craters, and trapped trenches).
     */
    private static boolean isTrappedInNaturalPit(ServerLevel level, BlockPos origin) {
        int startY = origin.getY();
        Set<BlockPos> seen = new HashSet<>(24);
        ArrayDeque<BlockPos> q = new ArrayDeque<>(24);
        q.add(origin);
        seen.add(origin);

        int checks = 0;
        while (!q.isEmpty() && checks++ < 18) {
            BlockPos cur = q.poll();
            if (cur.getY() >= startY + 2 && cur.distManhattan(origin) >= 2) {
                return false; // Found a walkable climb-out stair/rim!
            }
            if (cur.distManhattan(origin) >= 5 && level.canSeeSky(cur.above()) && cur.getY() >= startY) {
                // Verify player can keep stepping outward cleanly
                int higherOrFlat = 0;
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    if (BoryaTerrain.standable(level, cur.relative(d), BoryaTerrain.PLAYER_HEIGHT)
                            || BoryaTerrain.standable(level, cur.relative(d).above(), BoryaTerrain.PLAYER_HEIGHT)) {
                        higherOrFlat++;
                    }
                }
                if (higherOrFlat >= 2) {
                    return false;
                }
            }
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos flat = cur.relative(d);
                if (seen.add(flat) && BoryaTerrain.standable(level, flat, BoryaTerrain.PLAYER_HEIGHT)) {
                    q.add(flat);
                }
                BlockPos up = flat.above();
                if (BoryaTerrain.fits(level, cur.above(), BoryaTerrain.PLAYER_HEIGHT)
                        && seen.add(up) && BoryaTerrain.standable(level, up, BoryaTerrain.PLAYER_HEIGHT)) {
                    q.add(up);
                }
            }
        }
        return true;
    }

    /**
     * Picks the best soft/breakable block in adjacent pit walls to carve a stepped exit
     * (prioritizing upper blocks on falling sand/gravel columns so falling columns collapse cleanly).
     */
    private static BlockPos findBestPitEscapeWallBreak(
            ServerLevel level,
            BlockPos feet,
            UrbanEconomyAndProfessionsEngine economy,
            BlockPos currentBreaking
    ) {
        if (currentBreaking != null) {
            BlockState cur = level.getBlockState(currentBreaking);
            if (!cur.isAir() && !BoryaTerrain.passable(level, currentBreaking, cur)
                    && (economy == null || !economy.isArtificialBlock(currentBreaking))) {
                return currentBreaking;
            }
        }

        // First check direct adjacent 4 directions, prefer stepped climb (ahead.above -> ahead.above(2)) then tunnel
        for (int pass = 0; pass < 2; pass++) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos wall = feet.relative(d);
                // Check higher-up step break first (lets citizen walk UP out of sand pit!)
                BlockPos[] candidates = {wall.above(2), wall.above(), wall};
                for (BlockPos cand : candidates) {
                    BlockState s = level.getBlockState(cand);
                    if (s.isAir() || BoryaTerrain.passable(level, cand, s)) continue;
                    if (economy != null && economy.isArtificialBlock(cand)) continue;
                    if (!s.getFluidState().isEmpty() || s.getDestroySpeed(level, cand) < 0.0f) continue;
                    if (pass == 0 && !BoryaTerrain.isSoftBreakableTerrain(s)) continue;
                    // Avoid fluid leaks on neighboring blocks
                    if (!hasAdjacentFluid(level, cand)) {
                        return cand;
                    }
                }
            }
        }
        return null;
    }

    private static boolean hasAdjacentFluid(ServerLevel level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (!level.getFluidState(pos.relative(d)).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHazardCell(ServerLevel level, BlockPos pos) {
        BlockState s = level.getBlockState(pos);
        return s.getFluidState().is(FluidTags.LAVA)
                || BoryaTerrain.hurts(s)
                || BoryaTerrain.litCampfire(s);
    }

    private static BlockPos findSafestAdjacentDryCell(ServerLevel level, BlockPos center) {
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos n = center.relative(dir);
            if (!isHazardCell(level, n) && !isHazardCell(level, n.below())
                    && BoryaTerrain.passable(level, n) && BoryaTerrain.passable(level, n.above())) {
                return n;
            }
            BlockPos up = n.above();
            if (!isHazardCell(level, up) && !isHazardCell(level, up.below())
                    && BoryaTerrain.standable(level, up, BoryaTerrain.PLAYER_HEIGHT)) {
                return up;
            }
        }
        return null;
    }

    private static BlockPos findNearestWater(ServerLevel level, BlockPos center, int radius) {
        BlockPos best = null;
        double bestSq = Double.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dz = -radius; dz <= radius; dz += 2) {
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos p = center.offset(dx, dy, dz);
                    if (level.getFluidState(p).is(FluidTags.WATER)) {
                        double d2 = p.distSqr(center);
                        if (d2 < bestSq) {
                            bestSq = d2;
                            best = p;
                        }
                    }
                }
            }
        }
        return best;
    }

    private static ItemStack takeAnyScaffoldBlock(ChronicleBotEntity bot) {
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(Items.DIRT) || s.is(Items.SAND) || s.is(Items.RED_SAND) || s.is(Items.GRAVEL)
                    || s.is(Items.COBBLESTONE) || s.is(Items.OAK_PLANKS) || s.is(Items.SPRUCE_PLANKS)
                    || s.is(Items.BIRCH_PLANKS) || s.is(Items.COBBLED_DEEPSLATE)) {
                ItemStack single = s.copyWithCount(1);
                s.shrink(1);
                return single;
            }
        }
        return ItemStack.EMPTY;
    }

    private static net.minecraft.world.level.block.Block scaffoldBlockFor(ItemStack stack) {
        if (stack.is(Items.SAND)) return Blocks.SAND;
        if (stack.is(Items.RED_SAND)) return Blocks.RED_SAND;
        if (stack.is(Items.GRAVEL)) return Blocks.GRAVEL;
        if (stack.is(Items.COBBLESTONE)) return Blocks.COBBLESTONE;
        if (stack.is(Items.OAK_PLANKS)) return Blocks.OAK_PLANKS;
        if (stack.is(Items.SPRUCE_PLANKS)) return Blocks.SPRUCE_PLANKS;
        if (stack.is(Items.BIRCH_PLANKS)) return Blocks.BIRCH_PLANKS;
        if (stack.is(Items.COBBLED_DEEPSLATE)) return Blocks.COBBLED_DEEPSLATE;
        return Blocks.DIRT;
    }

    private static void steerDirect(ChronicleBotEntity bot, double tx, double tz, boolean jump, boolean sprint) {
        double dx = tx - bot.getX();
        double dz = tz - bot.getZ();
        float yaw = Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-dx, dz)));
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);
        bot.applySimulatedInputs(1.0f, 0.0f, jump, sprint, false);
    }
}
