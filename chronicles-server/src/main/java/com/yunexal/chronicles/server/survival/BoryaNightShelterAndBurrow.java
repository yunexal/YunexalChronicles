package com.yunexal.chronicles.server.survival;

import com.yunexal.chronicles.server.economy.UrbanEconomyAndProfessionsEngine;
import com.yunexal.chronicles.server.navigation.BoryaTerrain;
import com.yunexal.chronicles.server.nms.ChronicleBotEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Ported from Borya (mcfriend) home/HomeGuess.java + task/Shelter.java + task/Burrow.java:
 *  - Lightweight 3D flood-fill enclosed-house recognizer (verifies solid roof & walls),
 *  - At night (dayTime % 24000 >= 12900):
 *      1. If already inside an enclosed cottage/workshop/hall -> stay sheltered cleanly indoors!
 *      2. If the settlement already built at least one real House (`ledger.shelterHomes`), return NULL/false
 *         for emergency burrow so Baritone walks the citizen HOME through the oak door!
 *      3. ONLY if no built house exists yet (e.g. Day-1 open prairie) OR urgent panic far from town ->
 *         dig a temporary 2-block survival burrow and cleanly BACKFILL it on sunrise exit!
 */
public final class BoryaNightShelterAndBurrow {
    public static final class BurrowState {
        public boolean insideBurrow = false;
        public BlockPos roofCapPos = null;
        public BlockPos pitFloorPos = null;
    }

    private BoryaNightShelterAndBurrow() {
    }

    public static boolean isNightOrStorm(ServerLevel level) {
        long timeOfDay = level.getDayTime() % 24_000L;
        return timeOfDay >= 12_900L && timeOfDay <= 23_100L;
    }

    /**
     * Ported from Borya HomeGuess: lightweight bounded BFS verifying whether `origin` is inside
     * an enclosed roofed house (doesn't leak to open sky within 48 interior air cells!).
     */
    public static boolean isInsideEnclosedRoofedShelter(ServerLevel level, BlockPos origin) {
        if (level.canSeeSky(origin.above())) {
            return false;
        }
        Set<BlockPos> visited = new HashSet<>(56);
        ArrayDeque<BlockPos> queue = new ArrayDeque<>(56);
        queue.add(origin);
        visited.add(origin);

        int checked = 0;
        while (!queue.isEmpty() && checked++ < 48) {
            BlockPos cur = queue.poll();
            if (level.canSeeSky(cur.above())) {
                return false;
            }
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos next = cur.relative(dir);
                if (Math.abs(next.getX() - origin.getX()) > 6 || Math.abs(next.getZ() - origin.getZ()) > 6) {
                    continue;
                }
                if (visited.add(next) && BoryaTerrain.passable(level, next) && !BoryaTerrain.door(level, next)) {
                    queue.add(next);
                }
            }
        }
        return true;
    }

    public static BlockPos findNearestBuiltHouseShelter(
            BlockPos botPos,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger
    ) {
        if (ledger == null || ledger.shelterHomes.isEmpty()) {
            return null;
        }
        List<BlockPos> homes = ledger.shelterHomes;
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < homes.size(); i++) {
            BlockPos h = homes.get(i);
            double d = h.distSqr(botPos);
            if (d < bestDist) {
                bestDist = d;
                best = h;
            }
        }
        return best;
    }

    /**
     * Executes Borya's Night Shelter / Burrow / Dawn Clean-Backfill Exit cycle.
     * Returns true ONLY when the pioneer is safely sheltering indoors/inside a burrow OR exiting one;
     * returns false when a citizen needs to walk to a built house first!
     */
    public static boolean tickNightBurrowOrShelter(
            ChronicleBotEntity bot,
            ServerLevel level,
            BurrowState st,
            UrbanEconomyAndProfessionsEngine economy,
            UrbanEconomyAndProfessionsEngine.SettlementLedger ledger,
            boolean urgentPanic
    ) {
        boolean dangerousNight = isNightOrStorm(level) || urgentPanic;

        // 1. Sunrise -> clean exit & backfill burrow shaft so town plaza never accumulates holes!
        if (!dangerousNight) {
            if (st.insideBurrow) {
                if (st.roofCapPos != null && !level.getBlockState(st.roofCapPos).isAir()) {
                    bot.swing(InteractionHand.MAIN_HAND, true);
                    level.destroyBlock(st.roofCapPos, true, bot);
                    st.roofCapPos = null;
                    return true;
                }
                BlockPos feet = bot.blockPosition();
                if (!level.canSeeSky(feet.above())) {
                    if (bot.getY() >= feet.getY() + 0.30 && level.getBlockState(feet).canBeReplaced()) {
                        level.setBlock(feet, Blocks.DIRT.defaultBlockState(), 3);
                        bot.swing(InteractionHand.MAIN_HAND, true);
                    }
                    bot.applySimulatedInputs(0.0f, 0.0f, bot.onGround(), false, false);
                    return true;
                }
                // Fill the remaining 1-block pit directly below if we are now level with surrounding grass
                if (st.pitFloorPos != null && level.getBlockState(st.pitFloorPos).isAir()
                        && bot.getY() >= st.pitFloorPos.getY() + 0.85) {
                    level.setBlock(st.pitFloorPos, Blocks.GRASS_BLOCK.defaultBlockState(), 3);
                }
                st.insideBurrow = false;
                st.roofCapPos = null;
                st.pitFloorPos = null;
            }
            return false;
        }

        // 2. Already inside a finished roofed house OR an active burrow -> stay sheltered!
        if (st.insideBurrow || isInsideEnclosedRoofedShelter(level, bot.blockPosition())) {
            bot.clearInputs();
            return true;
        }

        // 3. If the colony ALREADY has a real built house within 80m, let the citizen walk home through its door!
        BlockPos realHome = findNearestBuiltHouseShelter(bot.blockPosition(), ledger);
        if (realHome != null && !urgentPanic && bot.blockPosition().distManhattan(realHome) <= 85) {
            return false; // Waypoint selector sends them to realHome!
        }

        // 4. Wilderness / Day-1 emergency 2-block dirt burrow ONLY outside town core & away from houses
        BlockPos feet = bot.blockPosition();
        BlockPos under1 = feet.below();
        BlockPos under2 = feet.below(2);
        BlockState s1 = level.getBlockState(under1);
        BlockState s2 = level.getBlockState(under2);

        boolean softDiggable = (s1.is(BlockTags.DIRT) || s1.is(Blocks.GRASS_BLOCK))
                && !economy.isArtificialBlock(under1.getX(), under1.getY(), under1.getZ())
                && !BoryaBreakingAndEscape.isLeakyToFluidOrGravity(level, under1)
                && !BoryaBreakingAndEscape.isLeakyToFluidOrGravity(level, under2);

        if (softDiggable && bot.onGround()) {
            bot.swing(InteractionHand.MAIN_HAND, true);
            level.destroyBlock(under1, true, bot);
            if (s2.is(BlockTags.DIRT) || s2.is(Blocks.STONE) || s2.is(Blocks.SAND)) {
                level.destroyBlock(under2, true, bot);
            }
            BlockPos cap = feet;
            if (level.getBlockState(cap).isAir()) {
                level.setBlock(cap, Blocks.DIRT.defaultBlockState(), 3);
                st.roofCapPos = cap.immutable();
                st.pitFloorPos = under1.immutable();
            }
            st.insideBurrow = true;
            bot.clearInputs();
            return true;
        }

        return false;
    }
}
